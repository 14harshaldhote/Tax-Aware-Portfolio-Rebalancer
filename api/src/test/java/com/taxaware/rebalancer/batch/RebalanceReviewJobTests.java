package com.taxaware.rebalancer.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.MarketDataHealth;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The nightly review against a real database. Not @Transactional: the job runs portfolios on its own
 * threads, each in its own transaction, so test data has to be committed.
 */
class RebalanceReviewJobTests extends IntegrationTestBase {

    static final LocalDate DAY = LocalDate.of(2026, 11, 27);

    @Autowired
    RebalanceReviewJob job;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    LockProvider locks;

    @MockitoBean
    QuantClient quant;

    long drifted;
    long onTarget;
    long alreadyProposed;

    @BeforeEach
    void setUp() {
        drifted = portfolio("Review: drifted");
        onTarget = portfolio("Review: on target");
        alreadyProposed = portfolio("Review: open proposal");
        jdbc.update("INSERT INTO optimization_run (portfolio_id, status, lambda_tax) VALUES (?, 'COMPLETED', 0.05)",
                alreadyProposed);
        when(quant.marketDataHealth()).thenReturn(health("OK"));
        when(quant.rebalanceCheck(anyLong())).thenAnswer(inv -> check(inv.getArgument(0), false));
        when(quant.rebalanceCheck(drifted)).thenReturn(check(drifted, true));
        when(quant.rebalanceCheck(alreadyProposed)).thenReturn(check(alreadyProposed, true));
    }

    @Test
    void proposesOnlyWhereNeededAndNeverTwiceForTheSamePortfolio() {
        long id = job.runLocked(null).orElseThrow();

        Map<String, Object> run = jdbc.queryForMap("SELECT * FROM batch_run WHERE id = ?", id);
        assertThat(run.get("status")).isEqualTo("COMPLETED");
        assertThat((Integer) run.get("proposals_created")).isGreaterThanOrEqualTo(1);
        assertThat((Integer) run.get("skipped")).isGreaterThanOrEqualTo(1);
        assertThat(openRuns(drifted)).isEqualTo(1);
        assertThat(openRuns(onTarget)).isZero();
        assertThat(openRuns(alreadyProposed)).isEqualTo(1);   // the existing one, not a second

        // Running again changes nothing for these portfolios: the new proposal is still open.
        job.runLocked(null);
        assertThat(openRuns(drifted)).isEqualTo(1);
    }

    @Test
    void stalePricesSkipTheWholeRunWithTheReason() {
        when(quant.marketDataHealth()).thenReturn(health("STALE"));

        long id = job.runLocked(null).orElseThrow();

        Map<String, Object> run = jdbc.queryForMap("SELECT status, detail, portfolios_seen FROM batch_run WHERE id = ?", id);
        assertThat(run.get("status")).isEqualTo("SKIPPED");
        assertThat((String) run.get("detail")).contains("STALE", "2026-11-26", "2026-11-27");
        assertThat(run.get("portfolios_seen")).isEqualTo(0);
        assertThat(openRuns(drifted)).isZero();
    }

    @Test
    void onePortfolioFailingIsCountedAndTheRestStillRun() {
        when(quant.rebalanceCheck(onTarget)).thenThrow(new IllegalStateException("engine hiccup"));

        long id = job.runLocked(null).orElseThrow();

        Map<String, Object> run = jdbc.queryForMap("SELECT status, failed, detail FROM batch_run WHERE id = ?", id);
        assertThat(run.get("status")).isEqualTo("COMPLETED");
        assertThat((Integer) run.get("failed")).isGreaterThanOrEqualTo(1);
        assertThat((String) run.get("detail")).contains("portfolio " + onTarget, "engine hiccup");
        assertThat(openRuns(drifted)).isEqualTo(1);
    }

    @Test
    void anotherInstanceHoldingTheLockMeansThisOneSkips() {
        var held = locks.lock(new LockConfiguration(Instant.now(), RebalanceReviewJob.JOB, Duration.ofMinutes(5),
                Duration.ZERO)).orElseThrow();
        try {
            assertThat(job.runLocked(null)).isEmpty();
        } finally {
            held.unlock();
        }
        assertThat(job.runLocked(null)).isPresent();
    }

    private long portfolio(String name) {
        return jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT u.id, ?, b.id, 1000 FROM app_user u, benchmark b WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class, name);
    }

    private int openRuns(long portfolioId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM optimization_run WHERE portfolio_id = ? AND status <> 'FAILED'",
                Integer.class, portfolioId);
    }

    private static RebalanceCheck check(long portfolioId, boolean needed) {
        return new RebalanceCheck(portfolioId, DAY, needed, needed ? List.of("drift 3.1% above 2.0%") : List.of(),
                0.01, needed ? 0.031 : 0.005, "AAPL", BigDecimal.ZERO, 0.01);
    }

    private static MarketDataHealth health(String status) {
        return new MarketDataHealth(status, DAY, "OK".equals(status) ? DAY : DAY.minusDays(1), true,
                "2026-11-27T17:30:00-05:00", List.of(), List.of(), List.of(), List.of());
    }
}

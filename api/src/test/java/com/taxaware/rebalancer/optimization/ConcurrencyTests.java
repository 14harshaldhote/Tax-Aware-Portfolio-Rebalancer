package com.taxaware.rebalancer.optimization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.ConflictException;
import com.taxaware.rebalancer.events.Streams;
import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeReason;
import com.taxaware.rebalancer.trade.TradeService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Real concurrent transactions against a real Postgres: these tests commit (no @Transactional), so
 * two threads really do compete for the same row locks.
 */
class ConcurrencyTests extends IntegrationTestBase {

    @Autowired
    OptimizationService service;

    @Autowired
    TradeService trades;

    @Autowired
    StuckRunSweeper sweeper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    long portfolioId;
    long ko;
    long pep;
    long koLot;

    @BeforeEach
    void setUp() {
        ko = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'KO'", Long.class);
        pep = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'PEP'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 60, 60) ON CONFLICT DO NOTHING", ko);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 150, 150) ON CONFLICT DO NOTHING", pep);
        portfolioId = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT u.id, 'Concurrency test', b.id, 10000 FROM app_user u, benchmark b
                WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class);
        koLot = jdbc.queryForObject("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, DATE '2022-01-03', 100, 100, 40) RETURNING id
                """, Long.class, portfolioId, ko);
    }

    @Test
    void twoSimultaneousApprovalsOfTheSameRunTradeOnlyOnce() throws Exception {
        long run = completedRun(sellKoBuyPep(), version());

        List<Object> outcomes = race(() -> service.approve(run), () -> service.approve(run));

        assertThat(outcomes).filteredOn(o -> o instanceof OptimizationDtos.ApprovalResult).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o instanceof BusinessRuleException).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE run_id = ?", Integer.class, run)).isEqualTo(2);
        assertThat(openKo()).isEqualByComparingTo("90");   // sold 10 once, not twice
    }

    @Test
    void twoProposalsFromTheSameHoldingsCannotBothBeApproved() throws Exception {
        long v = version();
        long first = completedRun(sellKoBuyPep(), v);
        long second = completedRun(sellKoBuyPep(), v);

        List<Object> outcomes = race(() -> service.approve(first), () -> service.approve(second));

        // Whichever wins the portfolio lock trades; the other sees a newer version and is refused.
        assertThat(outcomes).filteredOn(o -> o instanceof OptimizationDtos.ApprovalResult).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o instanceof ConflictException).hasSize(1);
        assertThat(openKo()).isEqualByComparingTo("90");
    }

    @Test
    void aManualTradeAfterTheProposalMakesItStale() {
        long run = completedRun(sellKoBuyPep(), version());
        trades.buy(portfolioId, new BuyRequest(pep, new BigDecimal("1"), TradeReason.MANUAL));

        assertThatThrownBy(() -> service.approve(run))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("has traded since proposal");
        assertThat(openKo()).isEqualByComparingTo("100");
    }

    @Test
    void everyTradeBumpsThePortfolioVersion() {
        long before = version();
        trades.buy(portfolioId, new BuyRequest(pep, new BigDecimal("1"), TradeReason.MANUAL));
        trades.buy(portfolioId, new BuyRequest(pep, new BigDecimal("1"), TradeReason.MANUAL));
        assertThat(version()).isEqualTo(before + 2);
    }

    @Test
    void sweeperRequeuesStuckRunsAndTimesOutAbandonedOnes() {
        long fresh = openRun("PENDING", "now()", null);
        long lostMessage = openRun("PENDING", "now() - interval '3 minutes'", null);
        long deadWorker = openRun("RUNNING", "now() - interval '10 minutes'", "now() - interval '9 minutes'");
        long busyWorker = openRun("RUNNING", "now() - interval '10 minutes'", "now() - interval '10 seconds'");
        long abandoned = openRun("PENDING", "now() - interval '45 minutes'", null);

        sweeper.sweep();

        List<String> requeued = redis.opsForStream().range(Streams.OPTIMIZATION_REQUESTED, Range.unbounded()).stream()
                .filter(m -> "true".equals(m.getValue().get("requeued")))
                .map(m -> String.valueOf(m.getValue().get("run_id"))).toList();
        assertThat(requeued).contains(String.valueOf(lostMessage), String.valueOf(deadWorker))
                .doesNotContain(String.valueOf(fresh), String.valueOf(busyWorker), String.valueOf(abandoned));
        assertThat(status(abandoned)).isEqualTo("FAILED");
        assertThat(status(fresh)).isEqualTo("PENDING");
    }

    // ------------------------------------------------------------------ helpers

    /** Start both calls at the same instant; return each one's result or exception. */
    private static List<Object> race(Callable<Object> a, Callable<Object> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> c : List.of(a, b)) {
                futures.add(pool.submit(() -> {
                    go.await();
                    try {
                        return c.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            go.countDown();
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : futures) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdown();
        }
    }

    private String sellKoBuyPep() {
        return """
                {"sells": [{"lot_id": %d, "security_id": %d, "ticker": "KO", "shares": 10, "price": 60,
                            "cost_basis": 40, "realized_gain": 200, "term": "LT"}],
                 "buys": [{"security_id": %d, "ticker": "PEP", "shares": 2, "price": 150, "amount": 300}]}
                """.formatted(koLot, ko, pep);
    }

    private long completedRun(String trades, long basedOnVersion) {
        String result = """
                {"portfolio_id": %d, "as_of": "2026-01-02", "lambda_tax": 0.05, "status": "COMPLETED",
                 "message": "ok", "tracking_error_before": 0.05, "tracking_error_after": 0.02,
                 "est_tax_cost": 40, "realized_short_term": 0, "realized_long_term": 200,
                 "harvested_losses": 0, "turnover": 0.1, "cash_after": 9900, %s
                """.formatted(portfolioId, trades.strip().substring(1));
        return jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, result, based_on_version)
                VALUES (?, 'COMPLETED', 0.05, CAST(? AS jsonb), ?) RETURNING id
                """, Long.class, portfolioId, result, basedOnVersion);
    }

    private long openRun(String status, String createdAt, String claimedAt) {
        return jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, params, created_at, claimed_at, claimed_by)
                VALUES (?, ?, 0.05, CAST('{"lambda_tax": 0.05, "kappa": null, "gain_budget": null}' AS jsonb), %s, %s, %s)
                RETURNING id
                """.formatted(createdAt, claimedAt == null ? "NULL" : claimedAt, claimedAt == null ? "NULL" : "'w1'"),
                Long.class, portfolioId, status);
    }

    private long version() {
        return jdbc.queryForObject("SELECT version FROM portfolio WHERE id = ?", Long.class, portfolioId);
    }

    private BigDecimal openKo() {
        return jdbc.queryForObject("SELECT open_qty FROM tax_lot WHERE id = ?", BigDecimal.class, koLot);
    }

    private String status(long runId) {
        return jdbc.queryForObject("SELECT status FROM optimization_run WHERE id = ?", String.class, runId);
    }
}

package com.taxaware.rebalancer.batch;

import com.taxaware.rebalancer.optimization.OptimizationDtos.ProposeRequest;
import com.taxaware.rebalancer.optimization.OptimizationService;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.MarketDataHealth;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The overnight review: after the US close, check every portfolio and queue a proposal for each one
 * that needs rebalancing, ready for an approver in the morning.
 *
 * <ol>
 *   <li>Take the cluster-wide lock, so only one API instance runs it.</li>
 *   <li>Check the price data first. If today's closes haven't arrived, every answer would be based on
 *       yesterday, so the run is SKIPPED with the reason rather than producing stale proposals.</li>
 *   <li>Walk the portfolios in pages by id (keyset: {@code WHERE id > last}, which stays fast at any
 *       size, unlike OFFSET), checking up to {@code parallelism} at a time. The quant engine's circuit
 *       breaker stops a sick engine from being hammered by thousands of calls.</li>
 *   <li>Skip portfolios that already have an open proposal (pending, running or awaiting approval).
 *       That also makes the job safe to run twice.</li>
 *   <li>One portfolio failing is counted, not fatal. The result is a batch_run row.</li>
 * </ol>
 * Proposals made here have no maker, so any approver may check them (four-eyes still applies to
 * people). The solve itself happens on the quant workers, through the usual stream.
 */
@Component
public class RebalanceReviewJob {

    public static final String JOB = "rebalance-review";
    private static final Logger log = LoggerFactory.getLogger(RebalanceReviewJob.class);
    private static final int MAX_ERRORS_KEPT = 5;

    private final JdbcTemplate jdbc;
    private final QuantClient quant;
    private final OptimizationService optimizations;
    private final LockingTaskExecutor locks;
    private final ObjectProvider<MeterRegistry> meters;
    private final boolean enabled;
    private final int parallelism;
    private final int pageSize;
    private final boolean skipOnBadPrices;
    private final Duration lockAtLeast;

    public RebalanceReviewJob(JdbcTemplate jdbc, QuantClient quant, OptimizationService optimizations,
                              LockingTaskExecutor locks, ObjectProvider<MeterRegistry> meters,
                              @Value("${rebalancer.batch.enabled:true}") boolean enabled,
                              @Value("${rebalancer.batch.parallelism:4}") int parallelism,
                              @Value("${rebalancer.batch.page-size:200}") int pageSize,
                              @Value("${rebalancer.batch.skip-on-bad-prices:true}") boolean skipOnBadPrices,
                              @Value("${rebalancer.batch.lock-at-least:30s}") Duration lockAtLeast) {
        this.jdbc = jdbc;
        this.quant = quant;
        this.optimizations = optimizations;
        this.locks = locks;
        this.meters = meters;
        this.enabled = enabled;
        this.parallelism = Math.max(1, parallelism);
        this.pageSize = Math.max(1, pageSize);
        this.skipOnBadPrices = skipOnBadPrices;
        this.lockAtLeast = lockAtLeast;
    }

    /** 17:30 New York time on weekdays: after the 16:00 close and the end-of-day price load. */
    @Scheduled(cron = "${rebalancer.batch.cron:0 30 17 * * MON-FRI}", zone = "${rebalancer.batch.zone:America/New_York}")
    public void nightly() {
        if (enabled) {
            runLocked(null).ifPresentOrElse(
                    id -> log.info("Nightly rebalance review finished: batch_run {}", id),
                    () -> log.info("Nightly rebalance review is running on another instance; skipped here"));
        }
    }

    /** Runs the review if no other instance is; returns the batch_run id, or empty if it was locked. */
    public Optional<Long> runLocked(Long triggeredBy) {
        // Held at most 2 h (if this instance dies the lock frees itself), and at least lockAtLeast, so an
        // instance whose clock fires a few seconds late doesn't start a second run right after the first.
        LockConfiguration lock = new LockConfiguration(Instant.now(), JOB, Duration.ofHours(2), lockAtLeast);
        try {
            var result = locks.executeWithLock(() -> run(triggeredBy), lock);
            return result.wasExecuted() ? Optional.ofNullable(result.getResult()) : Optional.empty();
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Rebalance review failed", e);
        }
    }

    long run(Long triggeredBy) {
        Long id = jdbc.queryForObject("INSERT INTO batch_run (job, status, triggered_by) VALUES (?, 'RUNNING', ?) RETURNING id",
                Long.class, JOB, triggeredBy);
        long runId = id == null ? 0 : id;
        Counts counts = new Counts();
        try {
            MarketDataHealth health = quant.marketDataHealth();
            if (!health.ok() && skipOnBadPrices) {
                finish(runId, "SKIPPED", counts, "Price data is " + health.status() + ": latest close "
                        + health.latestDate() + ", expected " + health.expectedDate() + ". No proposals made.");
                return runId;
            }
            try (ExecutorService pool = Executors.newFixedThreadPool(parallelism)) {
                long after = 0;
                while (true) {
                    List<Long> page = jdbc.queryForList("SELECT id FROM portfolio WHERE id > ? ORDER BY id LIMIT ?",
                            Long.class, after, pageSize);
                    if (page.isEmpty()) {
                        break;
                    }
                    CompletableFuture.allOf(page.stream()
                            .map(p -> CompletableFuture.runAsync(() -> review(p, counts), pool))
                            .toArray(CompletableFuture[]::new)).join();
                    after = page.getLast();
                }
            }
            finish(runId, "COMPLETED", counts, counts.errors.isEmpty() ? null : String.join("; ", counts.errors));
        } catch (RuntimeException e) {
            log.error("Rebalance review {} failed: {}", runId, e.getMessage());
            finish(runId, "FAILED", counts, e.getMessage());
        }
        return runId;
    }

    private void review(long portfolioId, Counts counts) {
        counts.seen.incrementAndGet();
        try {
            if (hasOpenProposal(portfolioId)) {
                counts.skipped.incrementAndGet();
                return;
            }
            RebalanceCheck check = quant.rebalanceCheck(portfolioId);
            if (check.shouldRebalance()) {
                optimizations.propose(portfolioId, new ProposeRequest(null, null, null, null));
                counts.created.incrementAndGet();
                log.info("Review: portfolio {} needs rebalancing ({})", portfolioId, String.join(", ", check.reasons()));
            }
        } catch (RuntimeException e) {
            counts.failed.incrementAndGet();
            counts.error("portfolio " + portfolioId + ": " + e.getMessage());
            log.warn("Review of portfolio {} failed: {}", portfolioId, e.getMessage());
        }
    }

    private boolean hasOpenProposal(long portfolioId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM optimization_run
                               WHERE portfolio_id = ? AND status IN ('PENDING', 'RUNNING', 'COMPLETED'))
                """, Boolean.class, portfolioId));
    }

    private void finish(long runId, String status, Counts c, String detail) {
        jdbc.update("""
                UPDATE batch_run SET status = ?, finished_at = now(), portfolios_seen = ?, proposals_created = ?,
                       skipped = ?, failed = ?, detail = ?
                WHERE id = ?
                """, status, c.seen.get(), c.created.get(), c.skipped.get(), c.failed.get(), detail, runId);
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter("rebalancer.batch.runs", "job", JOB, "status", status).increment();
            registry.counter("rebalancer.batch.proposals", "job", JOB).increment(c.created.get());
        }
    }

    private static final class Counts {
        final AtomicInteger seen = new AtomicInteger();
        final AtomicInteger created = new AtomicInteger();
        final AtomicInteger skipped = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final List<String> errors = Collections.synchronizedList(new ArrayList<>());

        void error(String message) {
            if (errors.size() < MAX_ERRORS_KEPT) {
                errors.add(message);
            }
        }
    }
}

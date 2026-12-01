package com.taxaware.rebalancer.ops;

import com.taxaware.rebalancer.batch.RebalanceReviewJob;
import com.taxaware.rebalancer.events.DeadLetters;
import com.taxaware.rebalancer.events.DeadLetters.DeadLetter;
import com.taxaware.rebalancer.events.OutboxRelay;
import com.taxaware.rebalancer.events.Streams;
import com.taxaware.rebalancer.quant.QuantResilience;
import com.taxaware.rebalancer.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Operator endpoints (admin only): the nightly batch, the outbox, dead letters and the quant circuit breaker. */
@RestController
@RequestMapping("/api/v1/ops")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Operations", description = "Batch runs, outbox, dead letters (admin only)")
public class OpsController {

    public record BatchRun(long id, String job, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                           Long triggeredBy, int portfoliosSeen, int proposalsCreated, int skipped, int failed,
                           String detail) {
    }

    public record Status(long outboxBacklog, OffsetDateTime oldestUnpublished, String quantCircuit,
                         Map<String, Long> deadLetters) {
    }

    private final JdbcTemplate jdbc;
    private final RebalanceReviewJob review;
    private final DeadLetters deadLetters;
    private final OutboxRelay outbox;
    private final QuantResilience quant;
    private final TaskExecutor executor;

    public OpsController(JdbcTemplate jdbc, RebalanceReviewJob review, DeadLetters deadLetters, OutboxRelay outbox,
                         QuantResilience quant, @Qualifier("applicationTaskExecutor") TaskExecutor executor) {
        this.jdbc = jdbc;
        this.review = review;
        this.deadLetters = deadLetters;
        this.outbox = outbox;
        this.quant = quant;
        this.executor = executor;
    }

    @GetMapping("/status")
    @Operation(summary = "Outbox backlog, quant circuit breaker state and dead-letter counts")
    public Status status() {
        Map<String, Long> dead = new LinkedHashMap<>();
        for (String stream : Streams.WITH_DEAD_LETTERS) {
            dead.put(stream, deadLetters.size(stream));
        }
        OffsetDateTime oldest = jdbc.queryForObject(
                "SELECT MIN(created_at) FROM outbox_event WHERE published_at IS NULL", OffsetDateTime.class);
        return new Status(outbox.backlog(), oldest, quant.state().name(), dead);
    }

    @PostMapping("/batch/rebalance-review")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Start the rebalance review now, in the background (skipped if it is already running)")
    public Map<String, String> runReview() {
        Long user = CurrentUser.find().map(CurrentUser::id).orElse(null);
        executor.execute(() -> review.runLocked(user));
        return Map.of("status", "STARTED", "results", "/api/v1/ops/batch-runs");
    }

    @GetMapping("/batch-runs")
    @Operation(summary = "Recent batch runs, newest first")
    public List<BatchRun> batchRuns(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return jdbc.query("""
                SELECT id, job, status, started_at, finished_at, triggered_by, portfolios_seen, proposals_created,
                       skipped, failed, detail
                FROM batch_run ORDER BY id DESC LIMIT ?
                """, (rs, i) -> new BatchRun(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getObject(4, OffsetDateTime.class), rs.getObject(5, OffsetDateTime.class),
                (Long) rs.getObject(6), rs.getInt(7), rs.getInt(8), rs.getInt(9), rs.getInt(10), rs.getString(11)), limit);
    }

    @GetMapping("/dead-letters/{stream}")
    @Operation(summary = "Messages parked on a stream's dead-letter stream, newest first")
    public List<DeadLetter> deadLetters(@PathVariable String stream,
                                        @RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
        return deadLetters.list(stream, limit);
    }

    @PostMapping("/dead-letters/{stream}/{id}/replay")
    @Operation(summary = "Send a parked message back to its stream once the cause is fixed")
    public Map<String, String> replay(@PathVariable String stream, @PathVariable String id) {
        return Map.of("stream", stream, "replayedAs", String.valueOf(deadLetters.replay(stream, id)));
    }
}

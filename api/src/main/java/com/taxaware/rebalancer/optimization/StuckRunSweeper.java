package com.taxaware.rebalancer.optimization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.events.StreamPublisher;
import com.taxaware.rebalancer.events.Streams;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Repairs the gap between the two stores.
 *
 * <p>Postgres and Redis can't share a transaction. Proposing a run is "commit the PENDING row,
 * then XADD"; if the API dies between the two, or Redis loses the message, the run would sit in
 * PENDING forever. Likewise a worker can die holding a RUNNING claim. Every minute this:
 * <ul>
 *   <li>re-queues PENDING runs older than {@code requeue-after} and RUNNING runs whose claim is
 *       older than {@code claim-stale-after} (safe: the worker's claim makes duplicates no-ops);</li>
 *   <li>fails runs still open after {@code give-up-after}, so the user sees an answer.</li>
 * </ul>
 * {@code FOR UPDATE SKIP LOCKED} lets several API instances sweep at once without picking the same
 * rows or waiting on each other. (The fuller fix is a transactional outbox table; see README.)
 */
@Component
public class StuckRunSweeper {

    private static final Logger log = LoggerFactory.getLogger(StuckRunSweeper.class);

    private final JdbcTemplate jdbc;
    private final StreamPublisher streams;
    private final ObjectMapper json;
    private final Duration requeueAfter;
    private final Duration claimStaleAfter;
    private final Duration giveUpAfter;

    public StuckRunSweeper(JdbcTemplate jdbc, StreamPublisher streams, ObjectMapper json,
                           @Value("${rebalancer.sweeper.requeue-after:2m}") Duration requeueAfter,
                           @Value("${rebalancer.sweeper.claim-stale-after:5m}") Duration claimStaleAfter,
                           @Value("${rebalancer.sweeper.give-up-after:30m}") Duration giveUpAfter) {
        this.jdbc = jdbc;
        this.streams = streams;
        this.json = json;
        this.requeueAfter = requeueAfter;
        this.claimStaleAfter = claimStaleAfter;
        this.giveUpAfter = giveUpAfter;
    }

    @Scheduled(fixedDelayString = "${rebalancer.sweeper.interval:60s}", initialDelayString = "${rebalancer.sweeper.interval:60s}")
    @Transactional
    public void sweep() {
        int failed = jdbc.update("""
                UPDATE optimization_run SET status = 'FAILED', completed_at = now(),
                       error = 'Timed out waiting for the optimizer'
                WHERE status IN ('PENDING', 'RUNNING') AND created_at < now() - make_interval(secs => ?)
                """, giveUpAfter.toSeconds());
        List<Map<String, Object>> stuck = jdbc.queryForList("""
                SELECT id, portfolio_id, lambda_tax, params::text AS params FROM optimization_run
                WHERE (status = 'PENDING' AND created_at < now() - make_interval(secs => ?))
                   OR (status = 'RUNNING' AND claimed_at < now() - make_interval(secs => ?))
                ORDER BY id LIMIT 50
                FOR UPDATE SKIP LOCKED
                """, requeueAfter.toSeconds(), claimStaleAfter.toSeconds());
        for (Map<String, Object> row : stuck) {
            streams.publish(Streams.OPTIMIZATION_REQUESTED, message(row));
        }
        if (failed > 0 || !stuck.isEmpty()) {
            log.warn("Sweeper: re-queued {} stuck runs, timed out {}", stuck.size(), failed);
        }
    }

    private Map<String, Object> message(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run_id", row.get("id"));
        m.put("portfolio_id", row.get("portfolio_id"));
        m.put("lambda_tax", row.get("lambda_tax"));
        JsonNode params = read((String) row.get("params"));
        m.put("kappa", text(params, "kappa"));
        m.put("gain_budget", text(params, "gain_budget"));
        JsonNode options = params.get("options");
        if (options != null && options.isObject()) {
            m.put("options", options.toString());
        }
        m.put("requeued", true);
        return m;
    }

    private JsonNode read(String params) {
        try {
            return params == null ? json.createObjectNode() : json.readTree(params);
        } catch (Exception e) {
            return json.createObjectNode();
        }
    }

    private static String text(JsonNode params, String field) {
        JsonNode v = params.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }
}

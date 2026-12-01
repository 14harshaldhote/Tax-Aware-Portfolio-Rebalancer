package com.taxaware.rebalancer.events;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Publishes outbox events the fast path missed, oldest first.
 *
 * <p>Only rows older than {@code grace} are picked up, so it doesn't race {@link Outbox#publishNow}
 * for an event committed a moment ago. {@code FOR UPDATE SKIP LOCKED} lets every API instance run
 * the relay at once: each takes different rows and none waits for another. If Redis fails, the batch
 * stops and the rest waits for the next tick, which keeps the order of events within a stream.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcTemplate jdbc;
    private final StreamPublisher streams;
    private final Outbox outbox;
    private final Duration grace;
    private final int batchSize;
    private final Duration retention;

    public OutboxRelay(JdbcTemplate jdbc, StreamPublisher streams, Outbox outbox, ObjectProvider<MeterRegistry> meters,
                       @Value("${rebalancer.outbox.grace:5s}") Duration grace,
                       @Value("${rebalancer.outbox.batch-size:100}") int batchSize,
                       @Value("${rebalancer.outbox.retention:7d}") Duration retention) {
        this.jdbc = jdbc;
        this.streams = streams;
        this.outbox = outbox;
        this.grace = grace;
        this.batchSize = batchSize;
        this.retention = retention;
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            // Alert when this keeps growing: events are being written but not delivered.
            Gauge.builder("rebalancer.outbox.backlog", this, OutboxRelay::backlog)
                    .description("Outbox events not yet published to Redis")
                    .register(registry);
        }
    }

    /** Returns how many events were published. */
    @Scheduled(fixedDelayString = "${rebalancer.outbox.interval:2s}", initialDelayString = "${rebalancer.outbox.interval:2s}")
    @Transactional
    public int relay() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, stream, payload::text AS payload FROM outbox_event
                WHERE published_at IS NULL AND created_at <= now() - make_interval(secs => ?)
                ORDER BY id LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, grace.toMillis() / 1000.0, batchSize);
        int published = 0;
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            try {
                streams.publish((String) row.get("stream"), outbox.read((String) row.get("payload")));
            } catch (RuntimeException e) {
                jdbc.update("UPDATE outbox_event SET attempts = attempts + 1, last_error = ? WHERE id = ?",
                        Outbox.truncate(e.getMessage()), id);
                log.warn("Outbox relay stopped at event {}: {}", id, e.getMessage());
                break;
            }
            jdbc.update("UPDATE outbox_event SET published_at = now(), attempts = attempts + 1 WHERE id = ?", id);
            published++;
        }
        if (published > 0) {
            log.info("Outbox relay published {} events", published);
        }
        return published;
    }

    /** Published events are only history: keep a week for debugging, then delete. */
    @Scheduled(cron = "${rebalancer.outbox.purge-cron:0 15 3 * * *}")
    public int purge() {
        return jdbc.update("DELETE FROM outbox_event WHERE published_at < now() - make_interval(secs => ?)",
                retention.toSeconds());
    }

    public long backlog() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL", Long.class);
        return n == null ? 0 : n;
    }
}

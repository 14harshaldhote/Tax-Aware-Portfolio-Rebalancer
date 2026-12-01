package com.taxaware.rebalancer.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional outbox: the reliable way to "change the database and announce it".
 *
 * <p>Postgres and Redis can't share a transaction. Writing the row and then calling XADD loses the
 * event if the process dies in between; calling XADD first announces a change that may then roll
 * back. So the event is written to {@code outbox_event} <em>inside</em> the business transaction
 * ({@link #enqueue}): both commit or neither does. Publishing is a separate step:
 * <ul>
 *   <li>{@link #publishNow} right after commit, so the worker normally hears about a run within
 *       milliseconds;</li>
 *   <li>{@link OutboxRelay} every couple of seconds, for anything that fast path missed (Redis was
 *       down, the process died).</li>
 * </ul>
 * Delivery is therefore at least once: an event can be published twice, never zero times.
 * Consumers are idempotent (the worker's conditional claim on the run row).
 *
 * <p>The current trace context travels in a {@code traceparent} field (W3C format), so the worker's
 * log lines carry the same trace id as the HTTP request that caused them.
 */
@Component
public class Outbox {

    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    private static final TypeReference<LinkedHashMap<String, String>> FIELDS = new TypeReference<>() { };

    /** An event as stored: its row id, stream and string fields. */
    public record Event(long id, String stream, Map<String, String> fields) {
    }

    private final JdbcTemplate jdbc;
    private final StreamPublisher streams;
    private final ObjectMapper json;
    private final ObjectProvider<Tracer> tracer;
    private final TransactionTemplate ownTx;

    public Outbox(JdbcTemplate jdbc, StreamPublisher streams, ObjectMapper json, ObjectProvider<Tracer> tracer,
                  PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.streams = streams;
        this.json = json;
        this.tracer = tracer;
        this.ownTx = new TransactionTemplate(txManager);
        // After commit the caller's transaction is finished: bookkeeping needs a fresh one.
        this.ownTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Store an event. Call inside the transaction that makes the change it announces. */
    public Event enqueue(String stream, Map<String, ?> fields) {
        Map<String, String> values = new LinkedHashMap<>();
        fields.forEach((k, v) -> values.put(k, v == null ? "" : v.toString()));
        String traceparent = traceparent();
        if (traceparent != null) {
            values.put("traceparent", traceparent);
        }
        Long id = jdbc.queryForObject("INSERT INTO outbox_event (stream, payload) VALUES (?, CAST(? AS jsonb)) RETURNING id",
                Long.class, stream, write(values));
        return new Event(id == null ? 0 : id, stream, values);
    }

    /**
     * Best effort, after commit: publish now and mark the row done. If Redis is down the row stays
     * unpublished and the relay retries it. Returns whether it was published.
     */
    public boolean publishNow(Event event) {
        try {
            streams.publish(event.stream(), event.fields());
        } catch (RuntimeException e) {
            log.warn("Could not publish outbox event {} to {} now ({}); the relay will retry",
                    event.id(), event.stream(), e.getMessage());
            ownTx.executeWithoutResult(s -> jdbc.update(
                    "UPDATE outbox_event SET attempts = attempts + 1, last_error = ? WHERE id = ? AND published_at IS NULL",
                    truncate(e.getMessage()), event.id()));
            return false;
        }
        ownTx.executeWithoutResult(s -> jdbc.update(
                "UPDATE outbox_event SET published_at = now(), attempts = attempts + 1 WHERE id = ? AND published_at IS NULL",
                event.id()));
        return true;
    }

    Map<String, String> read(String payload) {
        try {
            return json.readValue(payload, FIELDS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable outbox payload", e);
        }
    }

    private String write(Map<String, String> values) {
        try {
            return json.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise outbox event", e);
        }
    }

    private String traceparent() {
        Tracer t = tracer.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        if (span == null) {
            return null;
        }
        var ctx = span.context();
        return "00-" + ctx.traceId() + "-" + ctx.spanId() + "-" + (Boolean.TRUE.equals(ctx.sampled()) ? "01" : "00");
    }

    static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 500 ? s : s.substring(0, 500);
    }
}

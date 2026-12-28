package com.taxaware.rebalancer.audit;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.taxaware.rebalancer.security.CurrentUser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Append-only, hash-chained audit trail.
 *
 * <p>Each event is written in the <em>same transaction</em> as the action it records: if the trade
 * rolls back, so does its audit row, and a committed trade always has one. The row's hash covers
 * its content and the previous row's hash, so changing or deleting any past row breaks the chain
 * from there on; {@link #verify()} finds the first broken link. A transaction-scoped advisory lock
 * serialises appends so two concurrent events can't both claim the same predecessor.
 */
@Service
public class AuditService {

    static final String GENESIS = "0".repeat(64);

    public record AuditEvent(long id, OffsetDateTime occurredAt, Long actorId, String actorEmail, String action,
                             String entityType, Long entityId, Long portfolioId, String details) {
    }

    public record Verification(boolean valid, long checked, Long firstBrokenId) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditService(JdbcTemplate jdbc, ObjectMapper json) {
        // Sorted keys so the same details always hash the same way.
        this.jdbc = jdbc;
        this.json = json.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true)
                .configure(com.fasterxml.jackson.core.JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN, true);
    }

    /** Record an action by the current user (if any) inside the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, String entityType, Long entityId, Long portfolioId, Map<String, ?> details) {
        var user = CurrentUser.find();
        append(user.map(CurrentUser::id).orElse(null), user.map(CurrentUser::email).orElse(null), action, entityType,
                entityId, portfolioId, details);
    }

    /** For events with no logged-in user yet (login attempts): runs in its own transaction. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAs(Long actorId, String actorEmail, String action, Map<String, ?> details) {
        append(actorId, actorEmail, action, "user", actorId, null, details);
    }

    /**
     * A security alert (a signed record that failed its check). Its own transaction, so the alert is
     * kept even though the request that found the problem is refused and rolled back.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAlert(String action, String entityType, Long entityId, Long portfolioId, Map<String, ?> details) {
        record(action, entityType, entityId, portfolioId, details);
    }

    private void append(Long actorId, String actorEmail, String action, String entityType, Long entityId,
                        Long portfolioId, Map<String, ?> details) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext('audit_event'))", Object.class);
        String prev = jdbc.query("SELECT hash FROM audit_event ORDER BY id DESC LIMIT 1",
                rs -> rs.next() ? rs.getString(1) : GENESIS);
        String detailsJson = toJson(details);
        OffsetDateTime at = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        String hash = hash(prev, at, actorId, action, entityType, entityId, portfolioId, detailsJson);
        jdbc.update("""
                INSERT INTO audit_event (occurred_at, actor_id, actor_email, action, entity_type, entity_id, portfolio_id,
                                         details, prev_hash, hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                """, at, actorId, actorEmail, action, entityType, entityId, portfolioId, detailsJson, prev, hash);
    }

    @Transactional(readOnly = true)
    public List<AuditEvent> forPortfolio(long portfolioId, int page, int size) {
        return jdbc.query("""
                SELECT id, occurred_at, actor_id, actor_email, action, entity_type, entity_id, portfolio_id, details::text
                FROM audit_event WHERE portfolio_id = ? ORDER BY id DESC LIMIT ? OFFSET ?
                """, (rs, i) -> new AuditEvent(rs.getLong(1), rs.getObject(2, OffsetDateTime.class),
                (Long) rs.getObject(3), rs.getString(4), rs.getString(5), rs.getString(6), (Long) rs.getObject(7),
                (Long) rs.getObject(8), rs.getString(9)), portfolioId, size, (long) page * size);
    }

    /** Walk the whole chain and recompute every hash. */
    @Transactional(readOnly = true)
    public Verification verify() {
        String[] prev = {GENESIS};
        long[] checked = {0};
        Long[] broken = {null};
        jdbc.query("""
                SELECT id, occurred_at, actor_id, action, entity_type, entity_id, portfolio_id, details::text, prev_hash, hash
                FROM audit_event ORDER BY id
                """, rs -> {
            if (broken[0] != null) {
                return;
            }
            checked[0]++;
            String detailsJson = toJson(read(rs.getString(8)));
            String expected = hash(prev[0], rs.getObject(2, OffsetDateTime.class), (Long) rs.getObject(3),
                    rs.getString(4), rs.getString(5), (Long) rs.getObject(6), (Long) rs.getObject(7), detailsJson);
            if (!rs.getString(9).equals(prev[0]) || !rs.getString(10).equals(expected)) {
                broken[0] = rs.getLong(1);
            }
            prev[0] = rs.getString(10);
        });
        return new Verification(broken[0] == null, checked[0], broken[0]);
    }

    private String hash(String prev, OffsetDateTime at, Long actorId, String action, String entityType, Long entityId,
                        Long portfolioId, String detailsJson) {
        String material = String.join("|", prev, at.withOffsetSameInstant(ZoneOffset.UTC).toString(),
                String.valueOf(actorId), action, String.valueOf(entityType), String.valueOf(entityId),
                String.valueOf(portfolioId), detailsJson);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String toJson(Map<String, ?> details) {
        try {
            return json.writeValueAsString(details == null ? Map.of() : new TreeMap<>(details));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String text) {
        try {
            return json.readValue(text, TreeMap.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

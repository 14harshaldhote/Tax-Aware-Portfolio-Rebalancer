package com.taxaware.rebalancer.signing;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.ConflictException;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.common.ServiceUnavailableException;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues and checks quantum-safe signed records.
 *
 * <p><b>Issuing.</b> A record is written in the same transaction as what it describes: a trade and
 * its record commit together or not at all. Its payload holds the record number, the key id, the
 * algorithm, the subject and the facts, written as {@link CanonicalJson}, and those exact bytes are
 * signed with ML-DSA. If signing is down the trade still goes through and the record waits as PENDING;
 * {@link #retryPending()} signs it once the facts are confirmed unchanged.
 *
 * <p><b>Checking.</b> Before a report, a download or a statement, each record it relies on must pass
 * every step: it exists, it is signed, its key id is one the configuration trusts, the signature
 * verifies with that key's configured algorithm, the payload names this very subject and number, and
 * the facts in it still match the database. Any failure blocks the action, is written to the audit
 * trail as an alert in its own transaction, logged on the SECURITY_ALERT logger and counted in the
 * {@code rebalancer.records.check.failures} metric.
 *
 * <p>What this does not stop: someone who takes over the API server holds the signing key and can
 * sign fakes. See {@link RecordSigner}.
 */
@Service
public class SignedRecordService {

    private static final Logger log = LoggerFactory.getLogger(SignedRecordService.class);
    private static final Logger ALERT = LoggerFactory.getLogger("SECURITY_ALERT");
    static final int FORMAT_VERSION = 1;
    /** A PENDING record is only signed late while it is this fresh; after that a person has to look at it. */
    static final Duration RESIGN_WINDOW = Duration.ofHours(24);
    /** A PENDING record older than this shows up as a problem in the integrity report. */
    static final Duration PENDING_TOO_LONG = Duration.ofMinutes(10);
    private static final String CHECK_WITH = "/api/v1/signing-keys";

    /** Why a record failed its check. */
    public enum Failure {
        MISSING("there is no signed record for it"),
        PENDING("its record is not signed yet"),
        UNKNOWN_KEY("its record names a key the configuration does not trust"),
        BAD_SIGNATURE("its record's signature does not verify"),
        WRONG_SUBJECT("its record was made for something else"),
        CHANGED("the data no longer matches what was signed");

        private final String text;

        Failure(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    /** A stored record. */
    record Stored(long id, long recordNumber, RecordKind kind, String subject, Long portfolioId, String keyId,
                  String status, byte[] payload, byte[] signature, OffsetDateTime createdAt, OffsetDateTime signedAt) {
    }

    /** What a download returns: everything needed to check the record without trusting this server. */
    public record RecordView(long recordNumber, RecordKind kind, String subject, String keyId, String algorithm,
                             String status, String payload, String signature, Map<String, Object> content,
                             OffsetDateTime signedAt, String checkWith) {
    }

    public record Problem(Long recordNumber, String subject, String reason) {
    }

    public record IntegrityReport(boolean valid, AuditService.Verification auditChain, long records, long pending,
                                  long missingNumbers, List<Long> firstMissingNumbers, List<Problem> problems) {
    }

    private static final String COLUMNS = "id, record_number, kind, subject, portfolio_id, key_id, status, payload, "
            + "signature, created_at, signed_at";

    private static final RowMapper<Stored> ROW = (rs, i) -> new Stored(rs.getLong(1), rs.getLong(2),
            RecordKind.valueOf(rs.getString(3)), rs.getString(4), (Long) rs.getObject(5), rs.getString(6),
            rs.getString(7), rs.getBytes(8), rs.getBytes(9), rs.getObject(10, OffsetDateTime.class),
            rs.getObject(11, OffsetDateTime.class));

    private final JdbcTemplate jdbc;
    private final RecordContents contents;
    private final RecordSigner signer;
    private final RecordKeyring keyring;
    private final AuditService audit;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;

    @PersistenceContext
    private EntityManager em;

    public SignedRecordService(JdbcTemplate jdbc, RecordContents contents, RecordSigner signer, RecordKeyring keyring,
                               AuditService audit, ObjectProvider<MeterRegistry> meters) {
        this.jdbc = jdbc;
        this.contents = contents;
        this.signer = signer;
        this.keyring = keyring;
        this.audit = audit;
        this.meters = meters;
        this.clock = Clock.systemUTC();
    }

    // ------------------------------------------------------------------ issuing

    /** Signs a trade just booked, inside the trade's own transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void signTrade(long tradeId) {
        em.flush();   // the trade and its lot closures are read back with SQL, so they must be written first
        Map<String, Object> trade = Objects.requireNonNull(contents.trade(tradeId), "trade " + tradeId);
        issue(RecordKind.TRADE, RecordContents.tradeSubject(tradeId), (Long) trade.get("portfolioId"), trade);
    }

    /** Signs an approval decision, inside the approval's transaction, after its trades are booked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void signRunApproval(long runId) {
        em.flush();
        Map<String, Object> run = Objects.requireNonNull(contents.runApproval(runId), "run " + runId);
        issue(RecordKind.RUN_APPROVAL, RecordContents.runSubject(runId), (Long) run.get("portfolioId"), run);
    }

    /**
     * Signs a household's statement for a finished tax year, once. The trades it rests on are checked
     * first: a statement is never signed over tampered data.
     */
    @Transactional
    public RecordView issueTaxStatement(long portfolioId, int year) {
        int thisYear = OffsetDateTime.now(clock).getYear();
        if (year >= thisYear || year < 1900) {
            throw new BusinessRuleException("A tax statement can only be signed for a finished year (before " + thisYear + ")");
        }
        String subject = contents.taxSubject(portfolioId, year);
        if (find(RecordKind.TAX_STATEMENT, subject) != null) {
            throw new ConflictException("The " + year + " statement is already signed; download it instead");
        }
        requirePortfolioRecords(portfolioId);
        Stored stored = issue(RecordKind.TAX_STATEMENT, subject, portfolioId, contents.taxStatement(portfolioId, year));
        return view(stored);
    }

    /**
     * Signs the audit chain's current head. Takes the appenders' lock first, so every event with a
     * lower id has committed and the count it signs can't change later.
     */
    @Transactional
    public RecordView checkpointAudit() {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext('audit_event'))", Object.class);
        Long last = jdbc.queryForObject("SELECT MAX(id) FROM audit_event", Long.class);
        if (last == null) {
            throw new BusinessRuleException("The audit trail is empty; there is nothing to checkpoint yet");
        }
        String subject = RecordContents.auditSubject(last);
        Stored existing = find(RecordKind.AUDIT_CHECKPOINT, subject);
        if (existing != null) {
            return view(existing);
        }
        return view(issue(RecordKind.AUDIT_CHECKPOINT, subject, null, contents.auditCheckpoint(last)));
    }

    private Stored issue(RecordKind kind, String subject, Long portfolioId, Map<String, Object> content) {
        long number = Objects.requireNonNull(jdbc.queryForObject(
                "UPDATE signed_record_counter SET last_number = last_number + 1 WHERE id = 1 RETURNING last_number",
                Long.class));
        String keyId = signer.keyId();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("version", FORMAT_VERSION);
        envelope.put("kind", kind.name());
        envelope.put("recordNumber", number);
        envelope.put("keyId", keyId);
        envelope.put("algorithm", signer.algorithm());
        envelope.put("subject", subject);
        envelope.put("issuedAt", OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
        envelope.put("content", content);
        byte[] payload = CanonicalJson.write(envelope);
        byte[] signature = null;
        String status = "SIGNED";
        try {
            signature = signer.sign(payload);
        } catch (RuntimeException e) {
            // Keep the trade; the record waits and is signed by retryPending() once signing is back.
            status = "PENDING";
            log.error("Signing unavailable: record {} for {} kept as PENDING", number, subject, e);
            count("rebalancer.records.pending", "kind", kind.name());
        }
        Long id = jdbc.queryForObject("""
                INSERT INTO signed_record (record_number, kind, subject, portfolio_id, key_id, status, payload, signature,
                                           signed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN now() END) RETURNING id
                """, Long.class, number, kind.name(), subject, portfolioId, keyId, status, payload, signature,
                signature != null);
        return find(Objects.requireNonNull(id));
    }

    // ------------------------------------------------------------------ checking

    /** Checks one record against the data it describes; null means it passed. */
    Failure check(Stored r) {
        if (r == null) {
            return Failure.MISSING;
        }
        if (!"SIGNED".equals(r.status())) {
            return Failure.PENDING;
        }
        var key = keyring.trusted(r.keyId());
        if (key.isEmpty()) {
            return Failure.UNKNOWN_KEY;
        }
        if (!RecordCrypto.verify(key.get().algorithm(), key.get().key(), r.payload(), r.signature())) {
            return Failure.BAD_SIGNATURE;
        }
        Map<String, Object> envelope = CanonicalJson.read(r.payload());
        if (!r.kind().name().equals(envelope.get("kind")) || !r.subject().equals(envelope.get("subject"))
                || !String.valueOf(r.recordNumber()).equals(String.valueOf(envelope.get("recordNumber")))
                || !r.keyId().equals(envelope.get("keyId")) || !key.get().algorithm().equals(envelope.get("algorithm"))
                || !String.valueOf(FORMAT_VERSION).equals(String.valueOf(envelope.get("version")))) {
            return Failure.WRONG_SUBJECT;
        }
        Map<String, Object> now = currentContent(r);
        if (now == null || !Arrays.equals(CanonicalJson.write(contentOf(envelope)), CanonicalJson.write(now))) {
            return Failure.CHANGED;
        }
        return null;
    }

    /**
     * The record for this subject, or an exception: 409 if it fails (with an alert), 503 if it is
     * still waiting to be signed.
     */
    @Transactional
    public RecordView require(RecordKind kind, String subject, Long portfolioId) {
        Stored r = find(kind, subject);
        Failure failure = check(r);
        if (failure == Failure.PENDING) {
            throw new ServiceUnavailableException("The signed record for " + subject
                    + " is waiting to be signed; try again in a minute");
        }
        if (failure != null) {
            alert(r, kind, subject, portfolioId, failure);
            throw new RecordIntegrityException("Blocked: " + describe(subject) + " failed its integrity check because "
                    + failure.text() + ". The security team has been alerted.");
        }
        return view(r);
    }

    /**
     * Before any report on an account: every trade booked through the API in its household, every
     * record listed for those accounts and every approval behind them must pass.
     */
    @Transactional
    public void requirePortfolioRecords(long portfolioId) {
        List<Long> accounts = jdbc.queryForList("""
                SELECT id FROM portfolio WHERE id = ?
                   OR household_id = (SELECT household_id FROM portfolio WHERE id = ?) ORDER BY id
                """, Long.class, portfolioId, portfolioId);
        Set<String> trades = new LinkedHashSet<>();
        Set<String> runs = new LinkedHashSet<>();
        for (Long account : accounts) {
            jdbc.query("SELECT id, run_id FROM trade WHERE portfolio_id = ? AND record_required ORDER BY id", rs -> {
                trades.add(RecordContents.tradeSubject(rs.getLong(1)));
                Object run = rs.getObject(2);
                if (run != null) {
                    runs.add(RecordContents.runSubject(((Number) run).longValue()));
                }
            }, account);
            // Also every record already issued for the account: switching record_required off doesn't hide a trade.
            trades.addAll(jdbc.queryForList("SELECT subject FROM signed_record WHERE kind = 'TRADE' AND portfolio_id = ?",
                    String.class, account));
            runs.addAll(jdbc.queryForList(
                    "SELECT subject FROM signed_record WHERE kind = 'RUN_APPROVAL' AND portfolio_id = ?", String.class,
                    account));
        }
        trades.forEach(s -> require(RecordKind.TRADE, s, portfolioId));
        runs.forEach(s -> require(RecordKind.RUN_APPROVAL, s, portfolioId));
    }

    /** The whole store: audit chain, gaps in record numbers, every record and every trade that needs one. */
    @Transactional
    public IntegrityReport integrity() {
        AuditService.Verification chain = audit.verify();
        long last = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT last_number FROM signed_record_counter WHERE id = 1", Long.class));
        List<Long> missing = jdbc.queryForList("""
                SELECT g FROM generate_series(1::bigint, ?) g
                WHERE NOT EXISTS (SELECT 1 FROM signed_record r WHERE r.record_number = g) ORDER BY g LIMIT 50
                """, Long.class, last);
        long missingCount = Objects.requireNonNull(jdbc.queryForObject("""
                SELECT ? - COUNT(*) FROM signed_record WHERE record_number <= ?""", Long.class, last, last));
        List<Problem> problems = new ArrayList<>();
        long[] totals = {0, 0};
        OffsetDateTime stale = OffsetDateTime.now(clock).minus(PENDING_TOO_LONG);
        jdbc.query("SELECT " + COLUMNS + " FROM signed_record ORDER BY record_number", rs -> {
            Stored r = ROW.mapRow(rs, 0);
            totals[0]++;
            Failure f = check(r);
            if (f == Failure.PENDING) {
                totals[1]++;
                if (r.createdAt().isBefore(stale)) {
                    problems.add(new Problem(r.recordNumber(), r.subject(), "PENDING for more than "
                            + PENDING_TOO_LONG.toMinutes() + " minutes"));
                }
            } else if (f != null && problems.size() < 200) {
                problems.add(new Problem(r.recordNumber(), r.subject(), f.name() + ": " + f.text()));
            }
        });
        jdbc.query("""
                SELECT t.id FROM trade t WHERE t.record_required AND NOT EXISTS
                    (SELECT 1 FROM signed_record r WHERE r.kind = 'TRADE' AND r.subject = 'trade:' || t.id)
                ORDER BY t.id LIMIT 50
                """, rs -> {
            problems.add(new Problem(null, RecordContents.tradeSubject(rs.getLong(1)), "MISSING: " + Failure.MISSING.text()));
        });
        jdbc.query("""
                SELECT DISTINCT t.run_id FROM trade t WHERE t.record_required AND t.run_id IS NOT NULL AND NOT EXISTS
                    (SELECT 1 FROM signed_record r WHERE r.kind = 'RUN_APPROVAL' AND r.subject = 'run:' || t.run_id)
                ORDER BY t.run_id LIMIT 50
                """, rs -> {
            problems.add(new Problem(null, RecordContents.runSubject(rs.getLong(1)), "MISSING: " + Failure.MISSING.text()));
        });
        boolean valid = chain.valid() && missing.isEmpty() && problems.isEmpty();
        if (!valid) {
            count("rebalancer.records.check.failures", "reason", "INTEGRITY_REPORT");
            ALERT.error("Integrity check failed: audit chain valid={}, {} record number(s) missing, {} problem(s)",
                    chain.valid(), missingCount, problems.size());
            try {
                audit.recordAlert("INTEGRITY_CHECK_FAILED", "signed_record", null, null, Map.of(
                        "auditChainValid", chain.valid(), "missingRecordNumbers", missingCount,
                        "problems", problems.size(), "firstMissing", missing.isEmpty() ? "" : missing.getFirst().toString()));
            } catch (RuntimeException e) {
                ALERT.error("Could not write the audit alert for the integrity report", e);
            }
        }
        return new IntegrityReport(valid, chain, totals[0], totals[1], missingCount, missing, problems);
    }

    /**
     * Signs PENDING records left while signing was down. A record is only signed if the data it
     * describes still matches what was written when it was booked, and only within
     * {@link #RESIGN_WINDOW}; anything else waits for a person.
     */
    @Transactional
    public int retryPending() {
        List<Stored> pending = jdbc.query("SELECT " + COLUMNS + " FROM signed_record WHERE status = 'PENDING' "
                + "ORDER BY record_number LIMIT 100 FOR UPDATE SKIP LOCKED", ROW);
        OffsetDateTime oldest = OffsetDateTime.now(clock).minus(RESIGN_WINDOW);
        int signed = 0;
        for (Stored r : pending) {
            Map<String, Object> envelope = CanonicalJson.read(r.payload());
            if (r.createdAt().isBefore(oldest) || !signer.keyId().equals(envelope.get("keyId"))) {
                continue;   // too old, or the key changed since: reported by integrity(), handled by a person
            }
            Map<String, Object> now = currentContent(r);
            if (now == null || !Arrays.equals(CanonicalJson.write(contentOf(envelope)), CanonicalJson.write(now))) {
                alert(r, r.kind(), r.subject(), r.portfolioId(), Failure.CHANGED);
                continue;
            }
            byte[] signature;
            try {
                signature = signer.sign(r.payload());
            } catch (RuntimeException e) {
                log.warn("Signing still unavailable; {} record(s) waiting", pending.size());
                break;
            }
            jdbc.update("UPDATE signed_record SET status = 'SIGNED', signature = ?, signed_at = now() WHERE id = ?",
                    signature, r.id());
            signed++;
        }
        if (signed > 0) {
            log.info("Signed {} pending record(s)", signed);
        }
        return signed;
    }

    // ------------------------------------------------------------------ reading

    @Transactional(readOnly = true)
    public Long tradePortfolio(long tradeId) {
        List<Long> ids = jdbc.queryForList("SELECT portfolio_id FROM trade WHERE id = ?", Long.class, tradeId);
        if (ids.isEmpty()) {
            throw new NotFoundException("Trade " + tradeId + " not found");
        }
        return ids.getFirst();
    }

    @Transactional(readOnly = true)
    public boolean tradeNeedsRecord(long tradeId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT record_required FROM trade WHERE id = ?",
                Boolean.class, tradeId));
    }

    private Stored find(RecordKind kind, String subject) {
        List<Stored> rows = jdbc.query("SELECT " + COLUMNS + " FROM signed_record WHERE kind = ? AND subject = ?", ROW,
                kind.name(), subject);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Stored find(long id) {
        return jdbc.queryForObject("SELECT " + COLUMNS + " FROM signed_record WHERE id = ?", ROW, id);
    }

    /** What the database says now about the record's subject. */
    private Map<String, Object> currentContent(Stored r) {
        String[] parts = r.subject().split(":");
        try {
            return switch (r.kind()) {
                case TRADE -> contents.trade(Long.parseLong(parts[1]));
                case RUN_APPROVAL -> contents.runApproval(Long.parseLong(parts[1]));
                case AUDIT_CHECKPOINT -> contents.auditCheckpoint(Long.parseLong(parts[1]));
                case TAX_STATEMENT -> r.portfolioId() == null ? null
                        : contents.taxStatement(r.portfolioId(), Integer.parseInt(parts[parts.length - 1]));
            };
        } catch (RuntimeException e) {
            return null;   // a malformed subject or vanished rows: the record can't match anything
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> contentOf(Map<String, Object> envelope) {
        Object content = envelope.get("content");
        return content instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private RecordView view(Stored r) {
        Map<String, Object> envelope = CanonicalJson.read(r.payload());
        String algorithm = keyring.trusted(r.keyId()).map(RecordKeyring.TrustedKey::algorithm).orElse(null);
        Base64.Encoder b64 = Base64.getEncoder();
        return new RecordView(r.recordNumber(), r.kind(), r.subject(), r.keyId(), algorithm, r.status(),
                b64.encodeToString(r.payload()), r.signature() == null ? null : b64.encodeToString(r.signature()),
                contentOf(envelope), r.signedAt() == null ? null : r.signedAt().withOffsetSameInstant(ZoneOffset.UTC),
                CHECK_WITH);
    }

    private void alert(Stored r, RecordKind kind, String subject, Long portfolioId, Failure failure) {
        count("rebalancer.records.check.failures", "reason", failure.name());
        String number = r == null ? "" : String.valueOf(r.recordNumber());
        ALERT.error("Signed record check failed: kind={} subject={} record={} reason={}", kind, subject, number, failure);
        try {
            audit.recordAlert("RECORD_CHECK_FAILED", "signed_record", r == null ? null : r.id(), portfolioId, Map.of(
                    "kind", kind.name(), "subject", subject, "recordNumber", number, "reason", failure.name()));
        } catch (RuntimeException e) {
            // The block must stand even if the audit write fails; the log line and the metric remain.
            ALERT.error("Could not write the audit alert for {}", subject, e);
        }
    }

    private void count(String name, String tag, String value) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter(name, tag, value).increment();
        }
    }

    private static String describe(String subject) {
        String[] parts = subject.split(":");
        return switch (parts[0]) {
            case "trade" -> "Trade " + parts[1];
            case "run" -> "Approval of proposal " + parts[1];
            case "audit" -> "Audit checkpoint at event " + parts[1];
            default -> "Tax statement for " + parts[parts.length - 1];
        };
    }
}

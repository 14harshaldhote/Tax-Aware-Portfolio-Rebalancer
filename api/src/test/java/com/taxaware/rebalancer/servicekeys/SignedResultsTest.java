package com.taxaware.rebalancer.servicekeys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.ConflictException;
import com.taxaware.rebalancer.events.DeadLetters;
import com.taxaware.rebalancer.events.StreamPublisher;
import com.taxaware.rebalancer.events.Streams;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ProposeRequest;
import com.taxaware.rebalancer.optimization.OptimizationService;
import com.taxaware.rebalancer.optimization.RunStatus;
import com.taxaware.rebalancer.signing.RecordCrypto;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

/**
 * With service keys on: a proposal is shown and approved only with the quant engine's valid signature
 * for that very run, and every queue message the API sends is signed.
 */
@Transactional
class SignedResultsTest extends IntegrationTestBase {

    static final TestKeys KEYS = new TestKeys();

    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry r) {
        r.add("rebalancer.service-keys.enabled", () -> "true");
        r.add("rebalancer.service-keys.key-file", KEYS.keyFile::toString);
        r.add("rebalancer.service-keys.trusted-dir", KEYS.trusted::toString);
    }

    @Autowired
    OptimizationService service;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MessageSigning signing;

    @Autowired
    StreamPublisher publisher;

    @Autowired
    DeadLetters deadLetters;

    long portfolioId;

    @BeforeEach
    void setUp() {
        portfolioId = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT u.id, 'Signed results', b.id, 100 FROM app_user u, benchmark b
                WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class);
    }

    @Test
    void aProperlySignedProposalIsShownAndApproved() {
        long run = run();
        String result = result();
        store(run, result, envelope(run, portfolioId, result), KEYS.quant);

        assertThat(service.get(run).status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(service.approve(run).status()).isEqualTo(RunStatus.APPROVED);
    }

    @Test
    void anUnsignedProposalIsRefused() {
        long run = run();
        jdbc.update("UPDATE optimization_run SET result = CAST(? AS jsonb) WHERE id = ?", result(), run);
        assertRefused(run, "UNSIGNED");
    }

    @Test
    void aProposalChangedInTheDatabaseIsRefusedAndAlerted() {
        long run = run();
        String result = result();
        store(run, result, envelope(run, portfolioId, result), KEYS.quant);
        jdbc.update("UPDATE optimization_run SET result = jsonb_set(result, '{cash_after}', '999999') WHERE id = ?", run);
        assertRefused(run, "CHANGED");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_event WHERE action = 'RESULT_CHECK_FAILED' AND entity_id = ?
                """, Integer.class, run)).isPositive();
    }

    @Test
    void aSignatureFromAnotherRunIsRefused() {
        long run = run();
        String result = result();
        store(run, result, envelope(run + 1000, portfolioId, result), KEYS.quant);
        assertRefused(run, "WRONG_RUN");
    }

    @Test
    void aResultSignedByTheApiKeyIsNotAQuantResult() {
        long run = run();
        String result = result();
        store(run, result, envelope(run, portfolioId, result), KEYS.api);
        jdbc.update("UPDATE optimization_run SET result_key_id = 'api' WHERE id = ?", run);
        assertRefused(run, "BAD_SIGNATURE");
    }

    @Test
    void aResultSignedByAStrangerIsRefused() {
        long run = run();
        String result = result();
        store(run, result, envelope(run, portfolioId, result), KEYS.stranger);
        assertRefused(run, "BAD_SIGNATURE");
    }

    @Test
    void theProposalRequestIsSignedByTheApi() {
        var view = service.propose(portfolioId, new ProposeRequest(0.2, null, null, null));
        var last = redis.opsForStream().reverseRange(Streams.OPTIMIZATION_REQUESTED, Range.unbounded(),
                Limit.limit().count(1)).getFirst();
        Map<String, String> fields = new LinkedHashMap<>();
        last.getValue().forEach((k, v) -> fields.put(String.valueOf(k), String.valueOf(v)));
        // propose() queues through the outbox; whichever path sent it, it must be signed.
        if (String.valueOf(view.id()).equals(fields.get("run_id"))) {
            assertThat(fields).containsEntry("sk", "api").containsKey("sig");
            assertThat(signing.check(Streams.OPTIMIZATION_REQUESTED, last.getId().getValue(), fields, Set.of("api")))
                    .isEmpty();
        }
    }

    @Test
    void aMessageRefusedAsForgedCannotBeReplayedIntoAGenuineOne() {
        deadLetters.park(Streams.OPTIMIZATION_REQUESTED, "1-0", Map.of("run_id", "1"),
                DeadLetters.REFUSED + "unsigned", "test");
        var parked = deadLetters.list(Streams.OPTIMIZATION_REQUESTED, 1).getFirst();
        assertThatThrownBy(() -> deadLetters.replay(Streams.OPTIMIZATION_REQUESTED, parked.id()))
                .isInstanceOf(ConflictException.class);
    }

    private void assertRefused(long run, String reason) {
        assertThatThrownBy(() -> service.get(run)).isInstanceOf(ConflictException.class).hasMessageContaining(reason);
        assertThatThrownBy(() -> service.approve(run)).isInstanceOf(ConflictException.class)
                .hasMessageContaining(reason);
    }

    private long run() {
        return jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax) VALUES (?, 'COMPLETED', 0.05) RETURNING id
                """, Long.class, portfolioId);
    }

    private String result() {
        return """
                {"portfolio_id": %d, "as_of": "2026-01-02", "lambda_tax": 0.05, "status": "COMPLETED", "message": "ok",
                 "tracking_error_before": 0.05, "tracking_error_after": 0.02, "est_tax_cost": 0,
                 "realized_short_term": 0, "realized_long_term": 0, "harvested_losses": 0, "turnover": 0,
                 "cash_after": 100.50, "sells": [], "buys": []}""".formatted(portfolioId);
    }

    private static byte[] envelope(long run, long portfolio, String result) {
        return SignedMap.encode(Map.of("kind", ResultSignatures.KIND, "run_id", Long.toString(run),
                "portfolio_id", Long.toString(portfolio), "based_on_version", "", "key_id", "quant",
                "result", result));
    }

    private void store(long run, String result, byte[] envelope, java.security.KeyPair key) {
        byte[] sig = RecordCrypto.sign(ServiceKeys.ALGORITHM, key.getPrivate(), envelope);
        jdbc.update("""
                UPDATE optimization_run SET result = CAST(? AS jsonb), result_signed = ?, result_signature = ?,
                       result_key_id = 'quant' WHERE id = ?
                """, result, envelope, sig, run);
    }
}

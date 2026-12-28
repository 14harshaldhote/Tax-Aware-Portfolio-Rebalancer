package com.taxaware.rebalancer.servicekeys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.taxaware.rebalancer.signing.RecordCrypto;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** Queue messages: signed by the sender, refused if forged, changed, from the wrong service, old or replayed. */
class MessageSigningTest {

    static final String STREAM = "optimization.requested";
    final TestKeys keys = new TestKeys();
    final Map<String, String> seen = new HashMap<>();
    MessageSigning signing;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(i -> seen.putIfAbsent(i.getArgument(0), i.getArgument(1)) == null);
        when(values.get(anyString())).thenAnswer(i -> seen.get(i.<String>getArgument(0)));
        signing = new MessageSigning(new ServiceKeys(keys.properties()), redis);
    }

    @Test
    void aSignedMessagePassesAndCarriesItsSignature() {
        Map<String, String> signed = signing.sign(STREAM, Map.of("run_id", "7", "portfolio_id", "3"));
        assertThat(signed).containsKeys("sig", "sk", "mid", "ts").containsEntry("sk", "api");
        assertThat(signing.check(STREAM, "1-0", signed, Set.of("api"))).isEmpty();
        // The same entry delivered again (a restart) is still fine.
        assertThat(signing.check(STREAM, "1-0", signed, Set.of("api"))).isEmpty();
    }

    @Test
    void aChangedFieldIsRefused() {
        Map<String, String> signed = new LinkedHashMap<>(signing.sign(STREAM, Map.of("run_id", "7")));
        signed.put("run_id", "8");
        assertThat(signing.check(STREAM, "1-0", signed, Set.of("api"))).contains("bad signature or untrusted key");
    }

    @Test
    void aMessageMovedToAnotherStreamIsRefused() {
        Map<String, String> signed = signing.sign(STREAM, Map.of("run_id", "7"));
        assertThat(signing.check("optimization.completed", "1-0", signed, Set.of("api"))).isPresent();
    }

    @Test
    void anUnsignedMessageIsRefused() {
        assertThat(signing.check(STREAM, "1-0", Map.of("run_id", "7"), Set.of("api"))).contains("unsigned");
    }

    @Test
    void aKeyNotAllowedOnTheStreamIsRefused() {
        Map<String, String> signed = signing.sign(STREAM, Map.of("run_id", "7"));
        assertThat(signing.check(STREAM, "1-0", signed, Set.of("quant"))).isPresent();
    }

    @Test
    void anUntrustedKeyIsRefusedEvenUnderATrustedName() {
        Map<String, String> forged = new LinkedHashMap<>(Map.of("run_id", "7", "sk", "quant", "mid", "m1",
                "ts", Long.toString(Instant.now().toEpochMilli())));
        byte[] sig = RecordCrypto.sign(ServiceKeys.ALGORITHM, keys.stranger.getPrivate(),
                MessageSigning.bytes(STREAM, forged));
        forged.put("sig", Base64.getEncoder().encodeToString(sig));
        assertThat(signing.check(STREAM, "1-0", forged, Set.of("quant"))).isPresent();
    }

    @Test
    void aCopyAddedAgainIsAReplay() {
        Map<String, String> signed = signing.sign(STREAM, Map.of("run_id", "7"));
        assertThat(signing.check(STREAM, "1-0", signed, Set.of("api"))).isEmpty();
        assertThat(signing.check(STREAM, "2-0", signed, Set.of("api"))).contains("replay of 1-0");
    }

    @Test
    void anOldMessageIsRefused() {
        Map<String, String> old = new LinkedHashMap<>(Map.of("run_id", "7", "sk", "api", "mid", "m2",
                "ts", Long.toString(Instant.now().minus(Duration.ofDays(8)).toEpochMilli())));
        byte[] sig = RecordCrypto.sign(ServiceKeys.ALGORITHM, keys.api.getPrivate(), MessageSigning.bytes(STREAM, old));
        old.put("sig", Base64.getEncoder().encodeToString(sig));
        assertThat(signing.check(STREAM, "1-0", old, Set.of("api"))).contains("too old");
    }

    @Test
    void signingAgainReplacesTheOldSignatureFields() {
        Map<String, String> once = signing.sign(STREAM, Map.of("run_id", "7"));
        Map<String, String> twice = signing.sign(STREAM, once);
        assertThat(twice.get("mid")).isNotEqualTo(once.get("mid"));
        assertThat(signing.check(STREAM, "3-0", twice, Set.of("api"))).isEmpty();
    }

    @Test
    void aKeyThatDoesNotMatchItsPublicKeyStopsStartUp() throws Exception {
        java.nio.file.Files.writeString(keys.trusted.resolve("api.pub"),
                TestKeys.pem("PUBLIC KEY", keys.quant.getPublic().getEncoded()));
        assertThatThrownBy(() -> new ServiceKeys(keys.properties())).hasMessageContaining("does not match");
    }

    @Test
    void offMeansNothingIsSignedOrChecked() {
        ServiceKeys off = new ServiceKeys(new ServiceKeysProperties(false, null, null, null));
        MessageSigning none = new MessageSigning(off, mock(StringRedisTemplate.class));
        assertThat(none.sign(STREAM, Map.of("a", "1"))).isEqualTo(Map.of("a", "1"));
        assertThat(none.check(STREAM, "1-0", Map.of("a", "1"), Set.of("api"))).isEmpty();
    }
}

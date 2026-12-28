package com.taxaware.rebalancer.signing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.signing.tool.RecordTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The crypto rules without Spring or a database. */
class RecordCryptoTest {

    private static final byte[] DATA = "{\"amount\":\"100\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    @DisplayName("A signature verifies; one changed byte, another key or no signature doesn't")
    void signAndVerify() {
        KeyPair pair = RecordCrypto.generate("ML-DSA-65");
        byte[] signature = RecordCrypto.sign("ML-DSA-65", pair.getPrivate(), DATA);
        assertThat(RecordCrypto.verify("ML-DSA-65", pair.getPublic(), DATA, signature)).isTrue();

        byte[] changed = DATA.clone();
        changed[3] ^= 1;
        assertThat(RecordCrypto.verify("ML-DSA-65", pair.getPublic(), changed, signature)).isFalse();
        assertThat(RecordCrypto.verify("ML-DSA-65", RecordCrypto.generate("ML-DSA-65").getPublic(), DATA, signature))
                .isFalse();
        assertThat(RecordCrypto.verify("ML-DSA-65", pair.getPublic(), DATA, null)).isFalse();
        assertThat(RecordCrypto.verify("ML-DSA-65", pair.getPublic(), DATA, new byte[10])).isFalse();
    }

    @Test
    @DisplayName("The configured algorithm wins: a weaker key or signature under the same key id is refused")
    void noDowngrade() {
        KeyPair weak = RecordCrypto.generate("ML-DSA-44");
        byte[] signature = RecordCrypto.sign("ML-DSA-44", weak.getPrivate(), DATA);
        // The key id is configured for ML-DSA-65; a 44 key and signature can't pass as it.
        assertThat(RecordCrypto.verify("ML-DSA-65", weak.getPublic(), DATA, signature)).isFalse();
        assertThatThrownBy(() -> RecordCrypto.publicKey("ML-DSA-65", weak.getPublic().getEncoded()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RecordCrypto.algorithm("SHA1withRSA")).hasMessageContaining("not allowed");
        assertThatThrownBy(() -> RecordCrypto.algorithm("none")).hasMessageContaining("not allowed");
    }

    @Test
    @DisplayName("Backup algorithm: SLH-DSA (hash based, different maths) works the same way")
    void slhDsaBackup() {
        KeyPair pair = RecordCrypto.generate("SLH-DSA-SHA2-128S");
        byte[] signature = RecordCrypto.sign("SLH-DSA-SHA2-128S", pair.getPrivate(), DATA);
        assertThat(RecordCrypto.verify("SLH-DSA-SHA2-128S", pair.getPublic(), DATA, signature)).isTrue();
    }

    @Test
    @DisplayName("Old records still verify after a key change: the retired public key stays trusted")
    void keyRotation() {
        Map<String, String> k1 = RecordKeyring.makeDevelopmentKey("k1");
        RecordKeyring before = new RecordKeyring(new SigningProperties("k1", k1.get("privateKey"),
                Map.of("k1", new SigningProperties.KeySpec(k1.get("algorithm"), k1.get("publicKey"))), null, true));
        byte[] old = before.sign(DATA);

        Map<String, String> k2 = RecordKeyring.makeDevelopmentKey("k2");
        RecordKeyring after = new RecordKeyring(new SigningProperties("k2", k2.get("privateKey"), Map.of(
                "k1", new SigningProperties.KeySpec(k1.get("algorithm"), k1.get("publicKey")),
                "k2", new SigningProperties.KeySpec(k2.get("algorithm"), k2.get("publicKey"))), null, true));
        assertThat(after.currentKeyId()).isEqualTo("k2");
        var retired = after.trusted("k1").orElseThrow();
        assertThat(RecordCrypto.verify(retired.algorithm(), retired.key(), DATA, old)).isTrue();
        assertThat(after.publicKeys()).extracting(RecordKeyring.PublicKeyView::current).containsExactly(false, true);
    }

    @Test
    @DisplayName("Start-up refuses a private key that doesn't match its public key, and a missing key in production")
    void startupChecks() {
        Map<String, String> a = RecordKeyring.makeDevelopmentKey("a");
        Map<String, String> b = RecordKeyring.makeDevelopmentKey("b");
        assertThatThrownBy(() -> new RecordKeyring(new SigningProperties("a", b.get("privateKey"),
                Map.of("a", new SigningProperties.KeySpec(a.get("algorithm"), a.get("publicKey"))), null, true)))
                .hasMessageContaining("does not match");
        assertThatThrownBy(() -> new RecordKeyring(new SigningProperties(null, null, Map.of(), null, true)))
                .hasMessageContaining("must be set");
        assertThatThrownBy(() -> new RecordKeyring(new SigningProperties("a", a.get("privateKey"),
                Map.of("a", new SigningProperties.KeySpec("RSA", a.get("publicKey"))), null, true)))
                .hasMessageContaining("not allowed");
        assertThatThrownBy(() -> new RecordKeyring(new SigningProperties("Bad-Id", a.get("privateKey"),
                Map.of("Bad-Id", new SigningProperties.KeySpec(a.get("algorithm"), a.get("publicKey"))), null, true)))
                .hasMessageContaining("lowercase");
    }

    @Test
    @DisplayName("A development key is made once and reused after a restart")
    void developmentKeyFile(@TempDir Path dir) {
        Path file = dir.resolve("signing/dev-key.json");
        RecordKeyring first = new RecordKeyring(new SigningProperties(null, null, Map.of(), file.toString(), false));
        RecordKeyring second = new RecordKeyring(new SigningProperties(null, null, Map.of(), file.toString(), false));
        assertThat(Files.exists(file)).isTrue();
        assertThat(second.currentKeyId()).isEqualTo(first.currentKeyId());
        assertThat(second.isDevelopmentKey()).isTrue();
        byte[] signature = first.sign(DATA);
        var key = second.trusted(first.currentKeyId()).orElseThrow();
        assertThat(RecordCrypto.verify(key.algorithm(), key.key(), DATA, signature)).isTrue();
    }

    @Test
    @DisplayName("Canonical JSON: same facts, same bytes, whatever the decimal scale or key order")
    void canonicalJson() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("price", new java.math.BigDecimal("150.000000"));
        a.put("lots", List.of(Map.of("q", new java.math.BigDecimal("2.50"))));
        a.put("none", null);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("none", null);
        b.put("lots", List.of(Map.of("q", new java.math.BigDecimal("2.5"))));
        b.put("price", new java.math.BigDecimal("150"));
        assertThat(CanonicalJson.write(a)).isEqualTo(CanonicalJson.write(b));
        assertThat(new String(CanonicalJson.write(a), StandardCharsets.UTF_8))
                .isEqualTo("{\"lots\":[{\"q\":\"2.5\"}],\"none\":null,\"price\":\"150\"}");
        assertThat(CanonicalJson.write(CanonicalJson.read(CanonicalJson.write(a)))).isEqualTo(CanonicalJson.write(a));
    }

    @Test
    @DisplayName("The offline checker: keygen output, a valid record, a tampered one, and bad usage")
    void offlineChecker() throws Exception {
        ByteArrayOutputStream keygen = new ByteArrayOutputStream();
        RecordTool.keygen("k7", "ML-DSA-65", new PrintStream(keygen, true, StandardCharsets.UTF_8));
        String env = keygen.toString(StandardCharsets.UTF_8);
        assertThat(env).contains("SIGNING_CURRENT_KEY_ID=k7", "SIGNING_PRIVATE_KEY=",
                "REBALANCER_SIGNING_KEYS_K7_ALGORITHM=ML-DSA-65", "REBALANCER_SIGNING_KEYS_K7_PUBLICKEY=");

        KeyPair pair = RecordCrypto.generate("ML-DSA-65");
        byte[] payload = CanonicalJson.write(Map.of("version", 1, "kind", "TRADE", "recordNumber", 5, "keyId", "k7",
                "algorithm", "ML-DSA-65", "subject", "trade:9", "issuedAt", "2026-01-02T00:00Z",
                "content", Map.of("tradeId", 9)));
        Base64.Encoder b64 = Base64.getEncoder();
        String keys = "[{\"keyId\":\"k7\",\"algorithm\":\"ML-DSA-65\",\"publicKey\":\"%s\",\"current\":true}]"
                .formatted(b64.encodeToString(pair.getPublic().getEncoded()));
        String record = "{\"recordNumber\":5,\"kind\":\"TRADE\",\"subject\":\"trade:9\",\"keyId\":\"k7\","
                + "\"payload\":\"%s\",\"signature\":\"%s\"}";
        String signature = b64.encodeToString(RecordCrypto.sign("ML-DSA-65", pair.getPrivate(), payload));
        PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

        assertThat(RecordTool.verify(record.formatted(b64.encodeToString(payload), signature), keys, sink)).isZero();
        byte[] tampered = new String(payload, StandardCharsets.UTF_8).replace("\"tradeId\":9", "\"tradeId\":8")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(RecordTool.verify(record.formatted(b64.encodeToString(tampered), signature), keys, sink)).isOne();
        assertThat(RecordTool.verify(record.formatted(b64.encodeToString(payload), signature).replace("trade:9", "trade:8"),
                keys, sink)).isOne();   // a relabelled record
        assertThat(RecordTool.verify(record.formatted(b64.encodeToString(payload), signature), "[]", sink)).isOne();
        assertThat(RecordTool.run(new String[]{"what"}, sink, sink)).isEqualTo(2);
    }
}

package com.taxaware.rebalancer.servicekeys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.signing.RecordCrypto;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Service keys from the pki service: hybrid ML-DSA-65 + Ed25519, with plain ML-DSA-65 from older volumes. */
class HybridServiceKeysTest {

    static final byte[] DATA = "v1;3:run,1:7,".getBytes(StandardCharsets.US_ASCII);

    @Test
    void twoPemBlocksMakeAHybridKeyThatSignsWithBoth() {
        ServiceKeys keys = new ServiceKeys(new TestKeys().properties());
        assertThat(keys.algorithm()).isEqualTo(ServiceKeys.HYBRID);
        byte[] sig = keys.sign(DATA);
        assertThat(RecordCrypto.split(sig, "signature")).hasNumberOfRows(2);
        assertThat(keys.verify("api", DATA, sig, Set.of("api"))).isTrue();
    }

    @Test
    void aHybridSignerCannotBeDowngradedToMlDsaAlone() {
        TestKeys t = new TestKeys();
        ServiceKeys keys = new ServiceKeys(t.properties());
        RecordCrypto.HybridPrivateKey quant = (RecordCrypto.HybridPrivateKey) t.quant.getPrivate();
        byte[] pqOnly = RecordCrypto.sign(ServiceKeys.ALGORITHM, quant.pq(), DATA);
        assertThat(keys.verify("quant", DATA, pqOnly, Set.of("quant"))).isFalse();
        // Only the post-quantum half right, or only the classical half right: both refused.
        RecordCrypto.HybridPrivateKey stranger = (RecordCrypto.HybridPrivateKey) t.stranger.getPrivate();
        byte[] halfA = RecordCrypto.sign(ServiceKeys.HYBRID, new RecordCrypto.HybridPrivateKey(quant.pq(), stranger.classic()), DATA);
        byte[] halfB = RecordCrypto.sign(ServiceKeys.HYBRID, new RecordCrypto.HybridPrivateKey(stranger.pq(), quant.classic()), DATA);
        assertThat(keys.verify("quant", DATA, halfA, Set.of("quant"))).isFalse();
        assertThat(keys.verify("quant", DATA, halfB, Set.of("quant"))).isFalse();
        assertThat(keys.verify("quant", DATA, RecordCrypto.sign(ServiceKeys.HYBRID, t.quant.getPrivate(), DATA),
                Set.of("quant"))).isTrue();
    }

    @Test
    void anOlderPlainMlDsaFolderStillWorks() {
        TestKeys t = new TestKeys(ServiceKeys.ALGORITHM);
        ServiceKeys keys = new ServiceKeys(t.properties());
        assertThat(keys.algorithm()).isEqualTo(ServiceKeys.ALGORITHM);
        assertThat(keys.verify("api", DATA, keys.sign(DATA), Set.of("api"))).isTrue();
    }

    @Test
    void aKeyFileWithThreeBlocksOrAMismatchedPairIsRefused() throws Exception {
        TestKeys t = new TestKeys();
        Files.writeString(t.keyFile, TestKeys.pem("PRIVATE KEY", t.api.getPrivate())
                + TestKeys.pem("PRIVATE KEY", ((RecordCrypto.HybridPrivateKey) t.quant.getPrivate()).pq()));
        assertThatThrownBy(() -> new ServiceKeys(t.properties())).hasMessageContaining("must hold one key");

        // A hybrid private key whose public file is plain ML-DSA: start-up refuses the mix.
        TestKeys u = new TestKeys();
        Files.writeString(u.trusted.resolve("api.pub"),
                TestKeys.pem("PUBLIC KEY", ((RecordCrypto.HybridPublicKey) u.api.getPublic()).pq()));
        assertThatThrownBy(() -> new ServiceKeys(u.properties())).hasMessageContaining("does not match");
    }
}

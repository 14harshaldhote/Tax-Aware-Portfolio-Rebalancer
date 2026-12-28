package com.taxaware.rebalancer.signing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.signing.RecordCrypto.HybridPrivateKey;
import com.taxaware.rebalancer.signing.RecordCrypto.HybridPublicKey;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ML-DSA-65 + Ed25519: a forger has to break both. */
class HybridSignatureTest {

    private static final String HYBRID = RecordCrypto.HYBRID;
    private static final byte[] DATA = "{\"amount\":\"100\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    @DisplayName("New keys are hybrid, and a hybrid signature verifies")
    void defaultIsHybrid() {
        assertThat(RecordCrypto.DEFAULT_ALGORITHM).isEqualTo(HYBRID);
        KeyPair pair = RecordCrypto.generate(HYBRID);
        byte[] sig = RecordCrypto.sign(HYBRID, pair.getPrivate(), DATA);
        assertThat(RecordCrypto.verify(HYBRID, pair.getPublic(), DATA, sig)).isTrue();
        assertThat(RecordCrypto.verify(HYBRID, pair.getPublic(), "other".getBytes(StandardCharsets.UTF_8), sig))
                .isFalse();
    }

    @Test
    @DisplayName("Breaking either half is enough to fail: a wrong ML-DSA part or a wrong Ed25519 part")
    void bothHalvesMustHold() {
        KeyPair pair = RecordCrypto.generate(HYBRID);
        KeyPair other = RecordCrypto.generate(HYBRID);
        HybridPrivateKey mine = (HybridPrivateKey) pair.getPrivate();
        HybridPrivateKey theirs = (HybridPrivateKey) other.getPrivate();
        // A forger who could fake only the post-quantum half (good ML-DSA, wrong Ed25519) ...
        byte[] badClassic = RecordCrypto.sign(HYBRID, new HybridPrivateKey(mine.pq(), theirs.classic()), DATA);
        // ... or only the classical half (wrong ML-DSA, good Ed25519) still fails.
        byte[] badPq = RecordCrypto.sign(HYBRID, new HybridPrivateKey(theirs.pq(), mine.classic()), DATA);
        assertThat(RecordCrypto.verify(HYBRID, pair.getPublic(), DATA, badClassic)).isFalse();
        assertThat(RecordCrypto.verify(HYBRID, pair.getPublic(), DATA, badPq)).isFalse();

        byte[] good = RecordCrypto.sign(HYBRID, pair.getPrivate(), DATA);
        byte[][] parts = RecordCrypto.split(good, "signature");
        byte[] flipped = parts[1].clone();
        flipped[0] ^= 1;
        assertThat(RecordCrypto.verify(HYBRID, pair.getPublic(), DATA, RecordCrypto.join(parts[0], flipped))).isFalse();
    }

    @Test
    @DisplayName("No downgrade: a lone ML-DSA signature, a cut signature or a plain key is refused")
    void noDowngrade() {
        KeyPair pair = RecordCrypto.generate(HYBRID);
        HybridPrivateKey key = (HybridPrivateKey) pair.getPrivate();
        HybridPublicKey pub = (HybridPublicKey) pair.getPublic();
        byte[] pqOnly = RecordCrypto.sign("ML-DSA-65", key.pq(), DATA);
        assertThat(RecordCrypto.verify(HYBRID, pub, DATA, pqOnly)).isFalse();
        // The hybrid key can't be used as a plain ML-DSA key either.
        assertThat(RecordCrypto.verify("ML-DSA-65", pub, DATA, pqOnly)).isFalse();
        byte[] good = RecordCrypto.sign(HYBRID, key, DATA);
        assertThat(RecordCrypto.verify(HYBRID, pub, DATA, Arrays.copyOf(good, good.length - 1))).isFalse();
        assertThat(RecordCrypto.verify(HYBRID, pub, DATA, new byte[] {0, 0, 0, 0, 1, 2})).isFalse();
        assertThatThrownBy(() -> RecordCrypto.publicKey("ML-DSA-65", pub.getEncoded()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RecordCrypto.publicKey(HYBRID, pub.pq().getEncoded()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RecordCrypto.sign(HYBRID, key.pq(), DATA)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("A hybrid key survives encoding, and the keyring signs with it")
    void encodingAndKeyring() {
        KeyPair pair = RecordCrypto.generate(HYBRID);
        var pub = RecordCrypto.publicKey(HYBRID, pair.getPublic().getEncoded());
        var priv = RecordCrypto.privateKey(HYBRID, pair.getPrivate().getEncoded());
        assertThat(RecordCrypto.verify(HYBRID, pub, DATA, RecordCrypto.sign(HYBRID, priv, DATA))).isTrue();
        assertThat(priv.toString()).doesNotContain(Base64.getEncoder().encodeToString(priv.getEncoded()));

        Base64.Encoder b64 = Base64.getEncoder();
        RecordKeyring ring = new RecordKeyring(new SigningProperties("h1", b64.encodeToString(pair.getPrivate().getEncoded()),
                Map.of("h1", new SigningProperties.KeySpec(HYBRID, b64.encodeToString(pair.getPublic().getEncoded()))),
                null, true));
        assertThat(ring.currentAlgorithm()).isEqualTo(HYBRID);
        var trusted = ring.trusted("h1").orElseThrow();
        assertThat(RecordCrypto.verify(trusted.algorithm(), trusted.key(), DATA, ring.sign(DATA))).isTrue();
    }

    @Test
    @DisplayName("Records signed with an older plain ML-DSA key still verify next to a hybrid one")
    void oldKeysStillVerify() {
        KeyPair old = RecordCrypto.generate("ML-DSA-65");
        byte[] oldSig = RecordCrypto.sign("ML-DSA-65", old.getPrivate(), DATA);
        KeyPair current = RecordCrypto.generate(HYBRID);
        Base64.Encoder b64 = Base64.getEncoder();
        RecordKeyring ring = new RecordKeyring(new SigningProperties("h2", b64.encodeToString(current.getPrivate().getEncoded()),
                Map.of("r1", new SigningProperties.KeySpec("ML-DSA-65", b64.encodeToString(old.getPublic().getEncoded())),
                        "h2", new SigningProperties.KeySpec(HYBRID, b64.encodeToString(current.getPublic().getEncoded()))),
                null, true));
        var r1 = ring.trusted("r1").orElseThrow();
        assertThat(RecordCrypto.verify(r1.algorithm(), r1.key(), DATA, oldSig)).isTrue();
        // ... but an old key can't vouch for a record that claims the hybrid key's id.
        var h2 = ring.trusted("h2").orElseThrow();
        assertThat(RecordCrypto.verify(h2.algorithm(), h2.key(), DATA, oldSig)).isFalse();
    }
}

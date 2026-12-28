package com.taxaware.rebalancer.signing;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * The post-quantum signature primitives, in one place so the API and the offline checker do exactly
 * the same thing.
 *
 * <p>Only the algorithms below are accepted. The default for new keys is {@link #HYBRID}: an
 * ML-DSA-65 signature (FIPS 204, post-quantum) and an Ed25519 signature (RFC 8032, classical) over
 * the same bytes, and a record passes only if both do. A forger then has to break both: a quantum
 * computer alone doesn't break ML-DSA, and a flaw found later in ML-DSA alone doesn't break Ed25519.
 * Plain ML-DSA keys still verify the records they signed. SLH-DSA (FIPS 205, hash based) is the
 * backup if lattices are ever broken. Every call names the algorithm explicitly and a key of another
 * algorithm or parameter set is refused, so a key or a record can never talk the code into a weaker
 * algorithm.
 *
 * <p>A hybrid key or signature is the two parts joined: a 4-byte big-endian length, the ML-DSA part,
 * then the Ed25519 part (the same encoding as {@code quant/app/signing.py}).
 */
public final class RecordCrypto {

    /** ML-DSA-65 and Ed25519 together; both signatures must be valid. */
    public static final String HYBRID = "ML-DSA-65+ED25519";

    public static final String DEFAULT_ALGORITHM = HYBRID;

    public static final Set<String> ALLOWED = Set.of(HYBRID, "ML-DSA-44", "ML-DSA-65", "ML-DSA-87",
            "SLH-DSA-SHA2-128S", "SLH-DSA-SHA2-192S", "SLH-DSA-SHA2-256S");

    private static final String PQ_PART = "ML-DSA-65";
    private static final String CLASSIC_PART = "Ed25519";

    /** Used directly, never added to the JVM's provider list, so nothing else changes behaviour. */
    private static final Provider BC = new BouncyCastleProvider();

    private RecordCrypto() {
    }

    /** The canonical name of an allowed algorithm, or an exception for anything else. */
    public static String algorithm(String name) {
        String canonical = name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED.contains(canonical)) {
            throw new IllegalArgumentException("Signature algorithm '" + name + "' is not allowed; use one of " + ALLOWED);
        }
        return canonical;
    }

    public static KeyPair generate(String algorithm) {
        if (HYBRID.equals(algorithm(algorithm))) {
            KeyPair pq = generate(PQ_PART);
            KeyPair classic = plain(CLASSIC_PART);
            return new KeyPair(new HybridPublicKey(pq.getPublic(), classic.getPublic()),
                    new HybridPrivateKey(pq.getPrivate(), classic.getPrivate()));
        }
        return plain(algorithm(algorithm));
    }

    private static KeyPair plain(String algorithm) {
        try {
            return KeyPairGenerator.getInstance(algorithm, BC).generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not generate a " + algorithm + " key", e);
        }
    }

    /** Decodes an X.509 SubjectPublicKeyInfo; fails if the key is of another algorithm or parameter set. */
    public static PublicKey publicKey(String algorithm, byte[] x509) {
        if (HYBRID.equals(algorithm(algorithm))) {
            byte[][] parts = split(x509, "public key");
            return new HybridPublicKey(publicKey(PQ_PART, parts[0]), plainPublic(CLASSIC_PART, parts[1]));
        }
        return plainPublic(algorithm(algorithm), x509);
    }

    private static PublicKey plainPublic(String algorithm, byte[] x509) {
        try {
            return KeyFactory.getInstance(algorithm, BC).generatePublic(new X509EncodedKeySpec(x509));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Not a valid " + algorithm + " public key", e);
        }
    }

    /** Decodes a PKCS#8 private key; fails if the key is of another algorithm or parameter set. */
    public static PrivateKey privateKey(String algorithm, byte[] pkcs8) {
        if (HYBRID.equals(algorithm(algorithm))) {
            byte[][] parts = split(pkcs8, "private key");
            return new HybridPrivateKey(privateKey(PQ_PART, parts[0]), plainPrivate(CLASSIC_PART, parts[1]));
        }
        return plainPrivate(algorithm(algorithm), pkcs8);
    }

    private static PrivateKey plainPrivate(String algorithm, byte[] pkcs8) {
        try {
            return KeyFactory.getInstance(algorithm, BC).generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Not a valid " + algorithm + " private key", e);
        }
    }

    public static byte[] sign(String algorithm, PrivateKey key, byte[] data) {
        if (HYBRID.equals(algorithm(algorithm))) {
            if (!(key instanceof HybridPrivateKey hybrid)) {
                throw new IllegalArgumentException("A " + HYBRID + " signature needs a hybrid private key");
            }
            return join(sign(PQ_PART, hybrid.pq(), data), plainSign(CLASSIC_PART, hybrid.classic(), data));
        }
        return plainSign(algorithm(algorithm), key, data);
    }

    private static byte[] plainSign(String algorithm, PrivateKey key, byte[] data) {
        try {
            Signature signature = Signature.getInstance(algorithm, BC);
            signature.initSign(key);
            signature.update(data);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Signing failed", e);
        }
    }

    /** True only for a valid signature; a wrong key, wrong algorithm or garbage input is simply false. */
    public static boolean verify(String algorithm, PublicKey key, byte[] data, byte[] signatureBytes) {
        if (key == null || data == null || signatureBytes == null) {
            return false;
        }
        String alg;
        try {
            alg = algorithm(algorithm);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (HYBRID.equals(alg)) {
            if (!(key instanceof HybridPublicKey hybrid)) {
                return false;
            }
            byte[][] parts;
            try {
                parts = split(signatureBytes, "signature");
            } catch (IllegalArgumentException e) {
                return false;
            }
            // Both, always: a record is good only if the post-quantum and the classical signature are.
            boolean pq = verify(PQ_PART, hybrid.pq(), data, parts[0]);
            boolean classic = plainVerify(CLASSIC_PART, hybrid.classic(), data, parts[1]);
            return pq && classic;
        }
        if (key instanceof HybridPublicKey) {
            return false;
        }
        return plainVerify(alg, key, data, signatureBytes);
    }

    private static boolean plainVerify(String algorithm, PublicKey key, byte[] data, byte[] signatureBytes) {
        try {
            Signature signature = Signature.getInstance(algorithm, BC);
            signature.initVerify(key);
            signature.update(data);
            return signature.verify(signatureBytes);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /** The two parts of a hybrid key or signature joined: 4-byte length, post-quantum part, classical part. */
    public static byte[] join(byte[] pq, byte[] classic) {
        return ByteBuffer.allocate(4 + pq.length + classic.length).putInt(pq.length).put(pq).put(classic).array();
    }

    /** The inverse of {@link #join}; refuses anything that isn't exactly two non-empty parts. */
    public static byte[][] split(byte[] joined, String what) {
        if (joined == null || joined.length < 6) {
            throw new IllegalArgumentException("Not a hybrid " + what);
        }
        int n = ByteBuffer.wrap(joined, 0, 4).getInt();
        if (n <= 0 || n > joined.length - 5) {
            throw new IllegalArgumentException("Not a hybrid " + what);
        }
        return new byte[][] {Arrays.copyOfRange(joined, 4, 4 + n), Arrays.copyOfRange(joined, 4 + n, joined.length)};
    }

    /** An ML-DSA-65 public key and an Ed25519 public key used as one. */
    public record HybridPublicKey(PublicKey pq, PublicKey classic) implements PublicKey {
        private static final long serialVersionUID = 1L;

        @Override
        public String getAlgorithm() {
            return HYBRID;
        }

        @Override
        public String getFormat() {
            return "hybrid-X.509";
        }

        @Override
        public byte[] getEncoded() {
            return join(pq.getEncoded(), classic.getEncoded());
        }
    }

    /** An ML-DSA-65 private key and an Ed25519 private key used as one. */
    public record HybridPrivateKey(PrivateKey pq, PrivateKey classic) implements PrivateKey {
        private static final long serialVersionUID = 1L;

        @Override
        public String getAlgorithm() {
            return HYBRID;
        }

        @Override
        public String getFormat() {
            return "hybrid-PKCS#8";
        }

        @Override
        public byte[] getEncoded() {
            return join(pq.getEncoded(), classic.getEncoded());
        }

        @Override
        public String toString() {
            return "HybridPrivateKey[hidden]";
        }
    }
}

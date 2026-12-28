package com.taxaware.rebalancer.signing;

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
import java.util.Locale;
import java.util.Set;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/**
 * The post-quantum signature primitives, in one place so the API and the offline checker do exactly
 * the same thing.
 *
 * <p>Only the algorithms below are accepted. ML-DSA (FIPS 204, lattice based) is the default;
 * SLH-DSA (FIPS 205, hash based) is the backup if ML-DSA is ever broken: different maths, bigger
 * signatures. Every call names the algorithm explicitly and Bouncy Castle refuses a key of another
 * parameter set, so a key or a record can never talk the code into a weaker algorithm.
 */
public final class RecordCrypto {

    public static final String DEFAULT_ALGORITHM = "ML-DSA-65";

    public static final Set<String> ALLOWED = Set.of("ML-DSA-44", "ML-DSA-65", "ML-DSA-87",
            "SLH-DSA-SHA2-128S", "SLH-DSA-SHA2-192S", "SLH-DSA-SHA2-256S");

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
        try {
            return KeyPairGenerator.getInstance(algorithm(algorithm), BC).generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not generate a " + algorithm + " key", e);
        }
    }

    /** Decodes an X.509 SubjectPublicKeyInfo; fails if the key is of another algorithm or parameter set. */
    public static PublicKey publicKey(String algorithm, byte[] x509) {
        try {
            return KeyFactory.getInstance(algorithm(algorithm), BC).generatePublic(new X509EncodedKeySpec(x509));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Not a valid " + algorithm + " public key", e);
        }
    }

    /** Decodes a PKCS#8 private key; fails if the key is of another algorithm or parameter set. */
    public static PrivateKey privateKey(String algorithm, byte[] pkcs8) {
        try {
            return KeyFactory.getInstance(algorithm(algorithm), BC).generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Not a valid " + algorithm + " private key", e);
        }
    }

    public static byte[] sign(String algorithm, PrivateKey key, byte[] data) {
        try {
            Signature signature = Signature.getInstance(algorithm(algorithm), BC);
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
        try {
            Signature signature = Signature.getInstance(algorithm(algorithm), BC);
            signature.initVerify(key);
            signature.update(data);
            return signature.verify(signatureBytes);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }
}

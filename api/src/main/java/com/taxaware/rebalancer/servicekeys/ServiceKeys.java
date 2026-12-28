package com.taxaware.rebalancer.servicekeys;

import com.taxaware.rebalancer.signing.RecordCrypto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * This service's signing key and the public keys it trusts, read once at start-up.
 * With {@code rebalancer.service-keys.enabled=false} it holds nothing and {@link #enabled()} is false.
 *
 * <p>A key file with two PEM blocks (ML-DSA-65, then Ed25519) is a hybrid key: it signs with both
 * and a signer whose public key file has both must always send both signatures, each valid
 * ({@link RecordCrypto#HYBRID}). A file with one ML-DSA-65 block is a plain ML-DSA-65 key, which is
 * what an older pki volume holds.
 */
@Component
@EnableConfigurationProperties(ServiceKeysProperties.class)
public class ServiceKeys {

    public static final String ALGORITHM = "ML-DSA-65";
    public static final String HYBRID = RecordCrypto.HYBRID;
    private static final Logger log = LoggerFactory.getLogger(ServiceKeys.class);
    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN ([A-Z ]+)-----([A-Za-z0-9+/=\\s]+)-----END \\1-----");
    private static final Pattern KEY_ID = Pattern.compile("^[a-z0-9-]{1,40}$");

    private final boolean enabled;
    private final String keyId;
    private final String algorithm;
    private final PrivateKey privateKey;
    private final Map<String, Trusted> trusted;

    /** A trusted public key and the only algorithm its signatures are checked with. */
    record Trusted(String algorithm, PublicKey key) {
    }

    public ServiceKeys(ServiceKeysProperties props) {
        this.enabled = props.enabled();
        this.keyId = props.keyId();
        if (!enabled) {
            this.algorithm = null;
            this.privateKey = null;
            this.trusted = Map.of();
            return;
        }
        if (props.keyFile() == null || props.trustedDir() == null) {
            throw new IllegalStateException(
                    "rebalancer.service-keys.enabled needs key-file and trusted-dir (made by the pki service)");
        }
        List<byte[]> blocks = ders(read(Path.of(props.keyFile())), "PRIVATE KEY");
        this.algorithm = algorithmFor(blocks.size(), props.keyFile());
        this.privateKey = RecordCrypto.privateKey(algorithm, joined(blocks));
        this.trusted = readTrusted(Path.of(props.trustedDir()));
        Trusted own = trusted.get(keyId);
        if (own == null) {
            throw new IllegalStateException("No public key " + keyId + ".pub in " + props.trustedDir());
        }
        byte[] probe = "service-keys self test".getBytes(StandardCharsets.US_ASCII);
        if (!own.algorithm().equals(algorithm)
                || !RecordCrypto.verify(algorithm, own.key(), probe, RecordCrypto.sign(algorithm, privateKey, probe))) {
            throw new IllegalStateException("The service signing key does not match " + keyId + ".pub");
        }
        Map<String, String> algorithms = new TreeMap<>();
        trusted.forEach((id, t) -> algorithms.put(id, t.algorithm()));
        log.info("Service signing key {} ({}); trusted keys {}", keyId, algorithm, algorithms);
    }

    public boolean enabled() {
        return enabled;
    }

    public String keyId() {
        return keyId;
    }

    public byte[] sign(byte[] data) {
        if (!enabled) {
            throw new IllegalStateException("Service keys are off");
        }
        return RecordCrypto.sign(algorithm, privateKey, data);
    }

    /** The algorithm this service signs with: {@link #HYBRID}, or ML-DSA-65 with an older key. */
    public String algorithm() {
        return algorithm;
    }

    /** True only if the key is trusted, is one of those allowed, and the signature is valid. */
    public boolean verify(String signer, byte[] data, byte[] signature, Set<String> allowed) {
        if (signer == null || data == null || signature == null || !allowed.contains(signer)) {
            return false;
        }
        Trusted key = trusted.get(signer);
        return key != null && RecordCrypto.verify(key.algorithm(), key.key(), data, signature);
    }

    private static Map<String, Trusted> readTrusted(Path dir) {
        Map<String, Trusted> out = new TreeMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.pub")) {
            for (Path f : files) {
                String name = String.valueOf(f.getFileName());
                String id = name.substring(0, name.length() - ".pub".length());
                if (!KEY_ID.matcher(id).matches()) {
                    throw new IllegalStateException("Bad key id in file name " + f);
                }
                List<byte[]> blocks = ders(read(f), "PUBLIC KEY");
                String alg = algorithmFor(blocks.size(), String.valueOf(f));
                out.put(id, new Trusted(alg, RecordCrypto.publicKey(alg, joined(blocks))));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read trusted keys in " + dir, e);
        }
        return Map.copyOf(out);
    }

    private static String read(Path f) {
        try {
            return Files.readString(f, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + f, e);
        }
    }

    static byte[] der(String pem, String type) {
        return ders(pem, type).get(0);
    }

    /** Every PEM block of the type, in file order. */
    static List<byte[]> ders(String pem, String type) {
        List<byte[]> out = new ArrayList<>();
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            if (type.equals(m.group(1))) {
                out.add(Base64.getMimeDecoder().decode(m.group(2).getBytes(StandardCharsets.US_ASCII)));
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("No " + type + " block");
        }
        return out;
    }

    private static String algorithmFor(int blocks, String file) {
        return switch (blocks) {
            case 1 -> ALGORITHM;
            case 2 -> HYBRID;
            default -> throw new IllegalStateException(file + " must hold one key (ML-DSA-65) or two (ML-DSA-65, Ed25519)");
        };
    }

    private static byte[] joined(List<byte[]> blocks) {
        return blocks.size() == 1 ? blocks.get(0) : RecordCrypto.join(blocks.get(0), blocks.get(1));
    }
}

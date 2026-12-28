package com.taxaware.rebalancer.servicekeys;

import com.taxaware.rebalancer.signing.RecordCrypto;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Base64;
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
 * This service's ML-DSA-65 signing key and the public keys it trusts, read once at start-up.
 * With {@code rebalancer.service-keys.enabled=false} it holds nothing and {@link #enabled()} is false.
 */
@Component
@EnableConfigurationProperties(ServiceKeysProperties.class)
public class ServiceKeys {

    public static final String ALGORITHM = "ML-DSA-65";
    private static final Logger log = LoggerFactory.getLogger(ServiceKeys.class);
    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN ([A-Z ]+)-----([A-Za-z0-9+/=\\s]+)-----END \\1-----");
    private static final Pattern KEY_ID = Pattern.compile("^[a-z0-9-]{1,40}$");

    private final boolean enabled;
    private final String keyId;
    private final PrivateKey privateKey;
    private final Map<String, PublicKey> trusted;

    public ServiceKeys(ServiceKeysProperties props) {
        this.enabled = props.enabled();
        this.keyId = props.keyId();
        if (!enabled) {
            this.privateKey = null;
            this.trusted = Map.of();
            return;
        }
        if (props.keyFile() == null || props.trustedDir() == null) {
            throw new IllegalStateException(
                    "rebalancer.service-keys.enabled needs key-file and trusted-dir (made by the pki service)");
        }
        this.privateKey = RecordCrypto.privateKey(ALGORITHM, der(read(Path.of(props.keyFile())), "PRIVATE KEY"));
        this.trusted = readTrusted(Path.of(props.trustedDir()));
        PublicKey own = trusted.get(keyId);
        if (own == null) {
            throw new IllegalStateException("No public key " + keyId + ".pub in " + props.trustedDir());
        }
        byte[] probe = "service-keys self test".getBytes(StandardCharsets.US_ASCII);
        if (!RecordCrypto.verify(ALGORITHM, own, probe, RecordCrypto.sign(ALGORITHM, privateKey, probe))) {
            throw new IllegalStateException("The service signing key does not match " + keyId + ".pub");
        }
        log.info("Service signing key {} ({}); trusted keys {}", keyId, ALGORITHM, trusted.keySet());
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
        return RecordCrypto.sign(ALGORITHM, privateKey, data);
    }

    /** True only if the key is trusted, is one of those allowed, and the signature is valid. */
    public boolean verify(String signer, byte[] data, byte[] signature, Set<String> allowed) {
        if (signer == null || data == null || signature == null || !allowed.contains(signer)) {
            return false;
        }
        PublicKey key = trusted.get(signer);
        return key != null && RecordCrypto.verify(ALGORITHM, key, data, signature);
    }

    private static Map<String, PublicKey> readTrusted(Path dir) {
        Map<String, PublicKey> out = new TreeMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.pub")) {
            for (Path f : files) {
                String name = String.valueOf(f.getFileName());
                String id = name.substring(0, name.length() - ".pub".length());
                if (!KEY_ID.matcher(id).matches()) {
                    throw new IllegalStateException("Bad key id in file name " + f);
                }
                out.put(id, RecordCrypto.publicKey(ALGORITHM, der(read(f), "PUBLIC KEY")));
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
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            if (type.equals(m.group(1))) {
                return Base64.getMimeDecoder().decode(m.group(2).getBytes(StandardCharsets.US_ASCII));
            }
        }
        throw new IllegalArgumentException("No " + type + " block");
    }
}

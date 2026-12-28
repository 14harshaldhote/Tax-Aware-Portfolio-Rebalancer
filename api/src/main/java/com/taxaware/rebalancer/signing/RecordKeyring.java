package com.taxaware.rebalancer.signing;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Holds the signing key and every trusted public key, read once at start-up.
 *
 * <p>Trust comes only from configuration: a key id found in a record is looked up here, and the
 * algorithm used is the one configured for that id, never one written in the record. A configured
 * private key must match its configured public key (checked with a test signature) or the app does
 * not start.
 */
@Component
public class RecordKeyring {

    private static final Logger log = LoggerFactory.getLogger(RecordKeyring.class);
    /** Key ids end up in environment variable names (REBALANCER_SIGNING_KEYS_R1_PUBLICKEY), so keep them plain. */
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern KEY_ID = Pattern.compile("^[a-z0-9]{1,40}$");

    /** A trusted public key. */
    public record TrustedKey(String keyId, String algorithm, PublicKey key, String encoded) {
    }

    /** What the public key download shows. */
    public record PublicKeyView(String keyId, String algorithm, String publicKey, boolean current) {
    }

    private record CurrentKey(String keyId, String algorithm, PrivateKey key) {
    }

    private final Map<String, TrustedKey> trusted = new TreeMap<>();
    private final CurrentKey current;
    private final boolean development;

    public RecordKeyring(SigningProperties props) {
        props.keys().forEach((id, spec) -> trust(id, spec.algorithm(), spec.publicKey()));
        if (props.privateKey() != null && !props.privateKey().isBlank()) {
            current = configured(props);
            development = false;
        } else if (props.requireConfiguredKey()) {
            throw new IllegalStateException("rebalancer.signing.private-key (SIGNING_PRIVATE_KEY) must be set: "
                    + "require-configured-key is on");
        } else {
            current = development(props.devKeyFile());
            development = true;
        }
        log.info("Record signing key {} ({}){}; {} trusted public key(s)", current.keyId(), current.algorithm(),
                development ? " [DEVELOPMENT KEY: not for real records]" : "", trusted.size());
    }

    public String currentKeyId() {
        return current.keyId();
    }

    public String currentAlgorithm() {
        return current.algorithm();
    }

    public boolean isDevelopmentKey() {
        return development;
    }

    /** Signs with the current key. */
    public byte[] sign(byte[] payload) {
        return RecordCrypto.sign(current.algorithm(), current.key(), payload);
    }

    public Optional<TrustedKey> trusted(String keyId) {
        return Optional.ofNullable(keyId == null ? null : trusted.get(keyId));
    }

    public List<PublicKeyView> publicKeys() {
        List<PublicKeyView> out = new ArrayList<>();
        trusted.values().forEach(k -> out.add(new PublicKeyView(k.keyId(), k.algorithm(), k.encoded(),
                k.keyId().equals(current.keyId()))));
        return out;
    }

    private CurrentKey configured(SigningProperties props) {
        String id = props.currentKeyId();
        TrustedKey pub = id == null ? null : trusted.get(id);
        if (pub == null) {
            throw new IllegalStateException("rebalancer.signing.current-key-id '" + id
                    + "' has no public key under rebalancer.signing.keys");
        }
        PrivateKey key = RecordCrypto.privateKey(pub.algorithm(), decode(props.privateKey(), "private key"));
        byte[] probe = "rebalancer key check".getBytes(StandardCharsets.UTF_8);
        if (!RecordCrypto.verify(pub.algorithm(), pub.key(), probe, RecordCrypto.sign(pub.algorithm(), key, probe))) {
            throw new IllegalStateException("The signing private key does not match public key '" + id + "'");
        }
        return new CurrentKey(id, pub.algorithm(), key);
    }

    /** No configured key: a development key, kept in a file if one is given, else only in memory. */
    private CurrentKey development(String file) {
        if (file != null && !file.isBlank()) {
            Path path = Path.of(file);
            try {
                if (Files.exists(path)) {
                    @SuppressWarnings("unchecked")
                    Map<String, String> saved = new ObjectMapper().readValue(path.toFile(), Map.class);
                    return useDevelopmentKey(saved.get("keyId"), saved.get("algorithm"), saved.get("publicKey"),
                            saved.get("privateKey"));
                }
                Map<String, String> made = makeDevelopmentKey("dev" + suffix());
                Path parent = path.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(path, new ObjectMapper().writeValueAsString(made), StandardOpenOption.CREATE_NEW);
                restrict(path);
                log.warn("No signing key configured: made a development key in {}", path);
                return useDevelopmentKey(made.get("keyId"), made.get("algorithm"), made.get("publicKey"),
                        made.get("privateKey"));
            } catch (IOException e) {
                throw new IllegalStateException("Could not read or write the development signing key " + path, e);
            }
        }
        log.warn("No signing key configured: using a temporary in-memory key; records will not verify after a restart");
        Map<String, String> made = makeDevelopmentKey("temp" + suffix());
        return useDevelopmentKey(made.get("keyId"), made.get("algorithm"), made.get("publicKey"), made.get("privateKey"));
    }

    private CurrentKey useDevelopmentKey(String id, String algorithm, String publicKey, String privateKey) {
        if (!trusted.containsKey(id)) {
            trust(id, algorithm, publicKey);
        }
        TrustedKey pub = trusted.get(id);
        return new CurrentKey(id, pub.algorithm(), RecordCrypto.privateKey(pub.algorithm(), decode(privateKey, "private key")));
    }

    static Map<String, String> makeDevelopmentKey(String keyId) {
        KeyPair pair = RecordCrypto.generate(RecordCrypto.DEFAULT_ALGORITHM);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("keyId", keyId);
        out.put("algorithm", RecordCrypto.DEFAULT_ALGORITHM);
        out.put("publicKey", Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        out.put("privateKey", Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()));
        return out;
    }

    private void trust(String id, String algorithm, String publicKey) {
        if (id == null || !KEY_ID.matcher(id).matches()) {
            throw new IllegalStateException("Signing key id '" + id + "' must be 1-40 lowercase letters or digits");
        }
        String alg = RecordCrypto.algorithm(algorithm);
        String encoded = publicKey == null ? "" : publicKey.replaceAll("\\s", "");
        trusted.put(id, new TrustedKey(id, alg, RecordCrypto.publicKey(alg, decode(encoded, "public key " + id)), encoded));
    }

    private static byte[] decode(String base64, String what) {
        if (base64 == null) {
            throw new IllegalStateException("The signing " + what + " is missing");
        }
        try {
            return Base64.getDecoder().decode(base64.replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("The signing " + what + " is not valid base64", e);
        }
    }

    private static String suffix() {
        byte[] b = new byte[3];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private static void restrict(Path path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Not a POSIX file system; the file still only exists in a development setup.
        }
    }
}

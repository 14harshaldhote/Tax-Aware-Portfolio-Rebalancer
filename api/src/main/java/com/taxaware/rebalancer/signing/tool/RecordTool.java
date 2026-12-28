package com.taxaware.rebalancer.signing.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.signing.CanonicalJson;
import com.taxaware.rebalancer.signing.RecordCrypto;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;

/**
 * Command-line tool for signed records. Needs nothing but this jar: no database, no server.
 *
 * <pre>
 * keygen [key-id] [algorithm]       new signing key, printed as environment variables
 * verify record.json keys.json      check a downloaded record against the published public keys
 * </pre>
 *
 * Run it from the API image with
 * {@code docker compose run --rm --no-deps --entrypoint java api -cp /app/app.jar
 * com.taxaware.rebalancer.signing.tool.RecordTool verify /work/record.json /work/keys.json}
 * (mount the folder with the files at /work).
 *
 * <p>An auditor gets keys.json from {@code GET /api/v1/signing-keys} (or, better, from the firm
 * through another channel, so a compromised server can't hand out its own key) and the record from
 * its download endpoint. The check uses the algorithm that keys.json fixes for the record's key id,
 * never the one the record names.
 */
public final class RecordTool {

    private RecordTool() {
    }

    public static void main(String[] args) throws IOException {
        int code = run(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    /** Returns the process exit code: 0 valid, 1 invalid, 2 usage error. */
    public static int run(String[] args, PrintStream out, PrintStream err) throws IOException {
        if (args.length >= 1 && "keygen".equals(args[0])) {
            String keyId = args.length > 1 ? args[1] : "k1";
            String algorithm = args.length > 2 ? args[2] : RecordCrypto.DEFAULT_ALGORITHM;
            keygen(keyId, algorithm, out);
            return 0;
        }
        if (args.length == 3 && "verify".equals(args[0])) {
            return verify(Files.readString(Path.of(args[1]), StandardCharsets.UTF_8),
                    Files.readString(Path.of(args[2]), StandardCharsets.UTF_8), out);
        }
        err.println("Usage: RecordTool keygen [key-id] [algorithm]");
        err.println("       RecordTool verify record.json keys.json");
        return 2;
    }

    public static void keygen(String keyId, String algorithm, PrintStream out) {
        String alg = RecordCrypto.algorithm(algorithm);
        KeyPair pair = RecordCrypto.generate(alg);
        String upper = keyId.toUpperCase(Locale.ROOT);
        Base64.Encoder b64 = Base64.getEncoder();
        out.println("# Signing key " + keyId + " (" + alg + "). Put SIGNING_PRIVATE_KEY in your secret store, never in git.");
        out.println("SIGNING_CURRENT_KEY_ID=" + keyId);
        out.println("SIGNING_PRIVATE_KEY=" + b64.encodeToString(pair.getPrivate().getEncoded()));
        out.println("# Public key: app configuration. Keep it after a key change so old records still verify.");
        out.println("REBALANCER_SIGNING_KEYS_" + upper + "_ALGORITHM=" + alg);
        out.println("REBALANCER_SIGNING_KEYS_" + upper + "_PUBLICKEY=" + b64.encodeToString(pair.getPublic().getEncoded()));
    }

    /** Checks a downloaded record (the JSON a download endpoint returns) against keys.json. */
    public static int verify(String recordJson, String keysJson, PrintStream out) throws IOException {
        ObjectMapper json = new ObjectMapper();
        JsonNode record = json.readTree(recordJson);
        String keyId = record.path("keyId").asText();
        JsonNode key = null;
        for (JsonNode k : json.readTree(keysJson)) {
            if (keyId.equals(k.path("keyId").asText())) {
                key = k;
            }
        }
        if (key == null) {
            out.println("INVALID: key id '" + keyId + "' is not in the published keys");
            return 1;
        }
        if (record.path("signature").isNull() || record.path("signature").asText().isEmpty()) {
            out.println("INVALID: the record has no signature");
            return 1;
        }
        String algorithm = key.path("algorithm").asText();
        byte[] payload;
        boolean valid;
        try {
            payload = Base64.getDecoder().decode(record.path("payload").asText());
            valid = RecordCrypto.verify(algorithm,
                    RecordCrypto.publicKey(algorithm, Base64.getDecoder().decode(key.path("publicKey").asText())),
                    payload, Base64.getDecoder().decode(record.path("signature").asText()));
        } catch (IllegalArgumentException e) {
            out.println("INVALID: " + e.getMessage());
            return 1;
        }
        if (!valid) {
            out.println("INVALID: the signature does not match the payload (it was changed, or signed with another key)");
            return 1;
        }
        Map<String, Object> signed = CanonicalJson.read(payload);
        // The fields shown outside the payload must say the same as the signed ones.
        if (!String.valueOf(signed.get("recordNumber")).equals(record.path("recordNumber").asText())
                || !String.valueOf(signed.get("kind")).equals(record.path("kind").asText())
                || !String.valueOf(signed.get("subject")).equals(record.path("subject").asText())
                || !keyId.equals(signed.get("keyId")) || !algorithm.equals(signed.get("algorithm"))) {
            out.println("INVALID: the record's labels don't match what was signed");
            return 1;
        }
        out.println("VALID: record " + signed.get("recordNumber") + " (" + signed.get("kind") + ", " + signed.get("subject")
                + "), signed " + signed.get("issuedAt") + " with key " + keyId + " (" + algorithm + ")");
        out.println("Signed content: " + json.writeValueAsString(signed.get("content")));
        return 0;
    }
}

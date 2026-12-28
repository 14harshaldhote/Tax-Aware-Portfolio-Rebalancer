package com.taxaware.rebalancer.servicekeys;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Signs every queue message the API sends and checks every one it reads, the same way as the quant
 * engine's app/signing.py.
 *
 * <p>A signed message carries {@code sk} (key id), {@code mid} (a unique id), {@code ts} (epoch
 * milliseconds) and {@code sig} (ML-DSA-65 over every other field plus the stream name). A message is
 * refused if the signature is missing or wrong, the key is not one allowed for that stream, it is
 * older than a week, or its {@code mid} was already seen under another stream entry (a replay).
 */
@Component
public class MessageSigning {

    public static final String SIG = "sig";
    public static final String KEY_ID = "sk";
    public static final String MESSAGE_ID = "mid";
    public static final String ISSUED_AT = "ts";
    public static final Set<String> FIELDS = Set.of(SIG, KEY_ID, MESSAGE_ID, ISSUED_AT);
    static final Duration MAX_AGE = Duration.ofDays(7);

    private static final Logger ALERT = LoggerFactory.getLogger("SECURITY_ALERT");

    private final ServiceKeys keys;
    private final StringRedisTemplate redis;

    public MessageSigning(ServiceKeys keys, StringRedisTemplate redis) {
        this.keys = keys;
        this.redis = redis;
    }

    public boolean enabled() {
        return keys.enabled();
    }

    /** The fields with a fresh key id, message id, time and signature; unchanged when signing is off. */
    public Map<String, String> sign(String stream, Map<String, String> fields) {
        if (!keys.enabled()) {
            return fields;
        }
        Map<String, String> out = new LinkedHashMap<>();
        fields.forEach((k, v) -> {
            if (!FIELDS.contains(k)) {
                out.put(k, v);
            }
        });
        out.put(KEY_ID, keys.keyId());
        out.put(MESSAGE_ID, UUID.randomUUID().toString().replace("-", ""));
        out.put(ISSUED_AT, Long.toString(Instant.now().toEpochMilli()));
        out.put(SIG, Base64.getEncoder().encodeToString(keys.sign(bytes(stream, out))));
        return out;
    }

    /** Empty if the message is genuine and new, otherwise why it is refused. */
    public Optional<String> check(String stream, String entryId, Map<String, String> fields, Set<String> allowed) {
        if (!keys.enabled()) {
            return Optional.empty();
        }
        String sig = fields.get(SIG);
        if (sig == null || sig.isEmpty()) {
            return Optional.of("unsigned");
        }
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(sig);
        } catch (IllegalArgumentException e) {
            return Optional.of("bad signature");
        }
        if (!keys.verify(fields.get(KEY_ID), bytes(stream, fields), signature, allowed)) {
            return Optional.of("bad signature or untrusted key");
        }
        long issued;
        try {
            issued = Long.parseLong(fields.getOrDefault(ISSUED_AT, ""));
        } catch (NumberFormatException e) {
            return Optional.of("no time");
        }
        if (Instant.ofEpochMilli(issued).isBefore(Instant.now().minus(MAX_AGE))) {
            return Optional.of("too old");
        }
        String seen = "msg:seen:" + fields.get(MESSAGE_ID);
        Boolean first = redis.opsForValue().setIfAbsent(seen, entryId, MAX_AGE);
        if (!Boolean.TRUE.equals(first)) {
            String earlier = redis.opsForValue().get(seen);
            if (!entryId.equals(earlier)) {
                return Optional.of("replay of " + earlier);
            }
        }
        return Optional.empty();
    }

    public void alert(String stream, String entryId, String reason) {
        ALERT.error("SECURITY_ALERT FORGED_MESSAGE: {} {} refused: {}", stream, entryId, reason);
    }

    static byte[] bytes(String stream, Map<String, String> fields) {
        Map<String, String> body = new LinkedHashMap<>(fields);
        body.remove(SIG);
        body.put("_stream", stream);
        return SignedMap.encode(body);
    }
}

package com.taxaware.rebalancer.events;

import com.taxaware.rebalancer.common.ConflictException;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.servicekeys.MessageSigning;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Dead-letter streams: where a message goes when handling it keeps failing.
 *
 * <p>Without one, a consumer has two bad choices for a "poison" message: retry it forever (and
 * block everything behind it) or drop it (and lose it silently). Parking it on
 * {@code <stream>.dlq} with the error keeps the stream moving and leaves the message for a person
 * to inspect and, once the cause is fixed, replay. The quant worker parks
 * optimization.requested messages the same way after too many deliveries (worker.py).
 *
 * <p>Parked entries carry the original fields plus {@code dlq_*} fields: the original id, the error,
 * who parked it and when.
 */
@Component
public class DeadLetters {

    private static final Logger log = LoggerFactory.getLogger(DeadLetters.class);
    private static final String META = "dlq_";
    /** The start of the error of a message refused for its signature (here or by the quant worker). */
    public static final String REFUSED = "refused: ";

    public record DeadLetter(String id, String stream, String originalId, String error, String parkedBy,
                             Map<String, String> fields) {
    }

    private final StringRedisTemplate redis;
    private final StreamPublisher streams;

    public DeadLetters(StringRedisTemplate redis, StreamPublisher streams) {
        this.redis = redis;
        this.streams = streams;
    }

    public void park(String stream, String originalId, Map<String, String> fields, String error, String parkedBy) {
        Map<String, Object> entry = new LinkedHashMap<>(fields);
        entry.put(META + "original_id", originalId);
        entry.put(META + "error", Outbox.truncate(error));
        entry.put(META + "parked_by", parkedBy);
        entry.put(META + "parked_at", java.time.Instant.now().toString());
        try {
            streams.publish(dlq(stream), entry);
        } catch (RuntimeException e) {
            log.error("Could not park {} {} on its dead-letter stream: {}", stream, originalId, e.getMessage());
        }
    }

    /** Newest first. */
    public List<DeadLetter> list(String stream, int limit) {
        check(stream);
        List<MapRecord<String, Object, Object>> records = redis.opsForStream()
                .reverseRange(dlq(stream), Range.unbounded(), Limit.limit().count(limit));
        if (records == null) {
            return List.of();
        }
        return records.stream().map(r -> view(stream, r)).toList();
    }

    public long size(String stream) {
        check(stream);
        Long n = redis.opsForStream().size(dlq(stream));
        return n == null ? 0 : n;
    }

    /**
     * Send a parked message back to its stream (without the dlq_ fields, signed afresh by the API) and
     * delete it from the
     * dead-letter stream. Safe for optimization.requested: the worker's claim skips a run that was
     * already solved, so replaying something already handled does nothing.
     */
    public String replay(String stream, String id) {
        check(stream);
        List<MapRecord<String, Object, Object>> found = redis.opsForStream()
                .range(dlq(stream), Range.closed(id, id));
        if (found == null || found.isEmpty()) {
            throw new NotFoundException("No dead letter " + id + " on " + dlq(stream));
        }
        Map<Object, Object> parked = found.getFirst().getValue();
        if (String.valueOf(parked.get(META + "error")).startsWith(REFUSED)) {
            // Replaying would sign it with the API's key and make a forged message genuine.
            throw new ConflictException("Dead letter " + id + " was refused as forged or replayed ("
                    + parked.get(META + "error") + "); it cannot be replayed");
        }
        Map<String, String> original = new LinkedHashMap<>();
        parked.forEach((k, v) -> {
            String key = String.valueOf(k);
            if (!key.startsWith(META) && !MessageSigning.FIELDS.contains(key)) {
                original.put(key, String.valueOf(v));
            }
        });
        RecordId newId = streams.publish(stream, original);
        redis.opsForStream().delete(dlq(stream), id);
        log.info("Replayed dead letter {} from {} as {}", id, dlq(stream), newId);
        return newId == null ? null : newId.getValue();
    }

    private static DeadLetter view(String stream, MapRecord<String, Object, Object> r) {
        Map<String, String> fields = new LinkedHashMap<>();
        r.getValue().forEach((k, v) -> fields.put(String.valueOf(k), String.valueOf(v)));
        return new DeadLetter(r.getId().getValue(), stream, fields.remove(META + "original_id"),
                fields.remove(META + "error"), fields.remove(META + "parked_by"), fields);
    }

    private static void check(String stream) {
        if (!Streams.WITH_DEAD_LETTERS.contains(stream)) {
            throw new NotFoundException("No dead-letter stream for " + stream);
        }
    }

    static String dlq(String stream) {
        return stream + Streams.DEAD_LETTER_SUFFIX;
    }
}

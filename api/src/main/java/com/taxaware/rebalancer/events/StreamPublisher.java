package com.taxaware.rebalancer.events;

import java.util.LinkedHashMap;
import com.taxaware.rebalancer.servicekeys.MessageSigning;
import java.util.Map;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * XADD with approximate trimming. Field values are strings: that is all a stream stores. With service
 * keys on, every message is signed with the API's ML-DSA key (see MessageSigning).
 */
@Component
public class StreamPublisher {

    private final StringRedisTemplate redis;
    private final MessageSigning signing;

    public StreamPublisher(StringRedisTemplate redis, MessageSigning signing) {
        this.redis = redis;
        this.signing = signing;
    }

    public RecordId publish(String stream, Map<String, ?> fields) {
        Map<String, String> values = new LinkedHashMap<>();
        fields.forEach((k, v) -> values.put(k, v == null ? "" : v.toString()));
        return redis.opsForStream().add(StreamRecords.string(signing.sign(stream, values)).withStreamKey(stream),
                XAddOptions.maxlen(Streams.MAX_LEN).approximateTrimming(true));
    }
}

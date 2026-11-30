package com.taxaware.rebalancer.events;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** XADD with approximate trimming. Field values are strings: that is all a stream stores. */
@Component
public class StreamPublisher {

    private final StringRedisTemplate redis;

    public StreamPublisher(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public RecordId publish(String stream, Map<String, ?> fields) {
        Map<String, String> values = new LinkedHashMap<>();
        fields.forEach((k, v) -> values.put(k, v == null ? "" : v.toString()));
        return redis.opsForStream().add(StreamRecords.string(values).withStreamKey(stream),
                XAddOptions.maxlen(Streams.MAX_LEN).approximateTrimming(true));
    }
}

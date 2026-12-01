package com.taxaware.rebalancer.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.NotFoundException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.core.StringRedisTemplate;

class DeadLettersTests extends IntegrationTestBase {

    @Autowired
    DeadLetters deadLetters;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void aParkedMessageCanBeListedAndReplayedToItsStream() {
        deadLetters.park(Streams.PRICES_LOADED, "1-0", Map.of("rows", "42", "source", "test-dlq"), "boom", "api-test");

        var parked = deadLetters.list(Streams.PRICES_LOADED, 10);
        var mine = parked.stream().filter(d -> "test-dlq".equals(d.fields().get("source"))).findFirst().orElseThrow();
        assertThat(mine.error()).isEqualTo("boom");
        assertThat(mine.originalId()).isEqualTo("1-0");
        assertThat(mine.parkedBy()).isEqualTo("api-test");

        long before = deadLetters.size(Streams.PRICES_LOADED);
        deadLetters.replay(Streams.PRICES_LOADED, mine.id());

        assertThat(deadLetters.size(Streams.PRICES_LOADED)).isEqualTo(before - 1);
        var last = redis.opsForStream().reverseRange(Streams.PRICES_LOADED, Range.unbounded(), Limit.limit().count(1));
        assertThat(last.getFirst().getValue()).containsEntry("rows", "42").doesNotContainKey("dlq_error");
    }

    @Test
    void onlyKnownStreamsHaveDeadLetters() {
        assertThatThrownBy(() -> deadLetters.list("nope", 10)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> deadLetters.replay(Streams.PRICES_LOADED, "999999-0"))
                .isInstanceOf(NotFoundException.class);
    }
}

package com.taxaware.rebalancer.events;

import com.taxaware.rebalancer.backtest.BacktestService;
import com.taxaware.rebalancer.servicekeys.MessageSigning;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;
import org.springframework.data.redis.stream.StreamMessageListenerContainer.StreamMessageListenerContainerOptions;
import org.springframework.stereotype.Component;

/**
 * The API's stream readers, in consumer group "api":
 * <ul>
 *   <li>prices.eod.loaded: clear the backtest cache, because its answer depends on prices.</li>
 *   <li>optimization.completed: log the outcome with the run id in the MDC (searchable logs).</li>
 * </ul>
 * Each message is acknowledged after it is handled, so a restart re-delivers anything unfinished.
 * With service keys on, both streams only take messages signed by the quant engine (or replayed by the
 * API): anything else is
 * parked on the dead-letter stream unhandled and raised as a security alert.
 */
@Component
@ConditionalOnProperty(name = "rebalancer.streams.consumers-enabled", havingValue = "true", matchIfMissing = true)
public class StreamConsumers implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(StreamConsumers.class);
    /**
     * Who may send on the streams read here: prices and results come from the quant engine, and the
     * API itself signs a message an operator replays from the dead-letter stream.
     */
    private static final Set<String> QUANT = Set.of("quant", "api");

    private final RedisConnectionFactory connections;
    private final StringRedisTemplate redis;
    private final BacktestService backtests;
    private final DeadLetters deadLetters;
    private final MessageSigning signing;
    private final String consumerName;
    private StreamMessageListenerContainer<String, MapRecord<String, String, String>> container;

    public StreamConsumers(RedisConnectionFactory connections, StringRedisTemplate redis, BacktestService backtests,
                           DeadLetters deadLetters, MessageSigning signing,
                           @Value("${rebalancer.streams.consumer-name:}") String consumerName) {
        this.connections = connections;
        this.redis = redis;
        this.backtests = backtests;
        this.deadLetters = deadLetters;
        this.signing = signing;
        this.consumerName = consumerName.isBlank() ? "api-" + hostname() : consumerName;
    }

    void onPricesLoaded(MapRecord<String, String, String> message) {
        Map<String, String> f = message.getValue();
        log.info("Prices loaded ({} rows to {}, source {}): clearing backtest cache",
                f.get("rows"), f.get("last_date"), f.get("source"));
        backtests.evictAll();
    }

    void onOptimizationCompleted(MapRecord<String, String, String> message) {
        Map<String, String> f = message.getValue();
        MDC.put("runId", f.get("run_id"));
        try {
            log.info("Optimisation run {} for portfolio {} finished: {} ({})",
                    f.get("run_id"), f.get("portfolio_id"), f.get("status"), f.get("detail"));
        } finally {
            MDC.remove("runId");
        }
    }

    @Override
    public void start() {
        createGroup(Streams.PRICES_LOADED);
        createGroup(Streams.OPTIMIZATION_COMPLETED);
        var options = StreamMessageListenerContainerOptions.builder()
                .pollTimeout(Duration.ofSeconds(2))
                .errorHandler(e -> log.warn("Stream read failed: {}", e.getMessage()))
                .build();
        container = StreamMessageListenerContainer.create(connections, options);
        subscribe(Streams.PRICES_LOADED, this::onPricesLoaded);
        subscribe(Streams.OPTIMIZATION_COMPLETED, this::onOptimizationCompleted);
        container.start();
        log.info("Stream consumer {} started", consumerName);
    }

    private void subscribe(String stream, java.util.function.Consumer<MapRecord<String, String, String>> handler) {
        container.receive(Consumer.from(Streams.API_GROUP, consumerName),
                StreamOffset.create(stream, ReadOffset.lastConsumed()),
                message -> {
                    Optional<String> refused = signing.check(stream, message.getId().getValue(), message.getValue(),
                            QUANT);
                    if (refused.isPresent()) {
                        signing.alert(stream, message.getId().getValue(), refused.get());
                        deadLetters.park(stream, message.getId().getValue(), message.getValue(),
                                DeadLetters.REFUSED + refused.get(), consumerName);
                        redis.opsForStream().acknowledge(stream, Streams.API_GROUP, message.getId());
                        return;
                    }
                    try {
                        handler.accept(message);
                    } catch (RuntimeException e) {
                        log.error("Handling {} {} failed: {}; moved to {}{}", stream, message.getId(), e.getMessage(),
                                stream, Streams.DEAD_LETTER_SUFFIX);
                        deadLetters.park(stream, message.getId().getValue(), message.getValue(), e.getMessage(),
                                consumerName);
                    }
                    // Acknowledge either way: a message that fails every time must not block the stream.
                    // A failed one is parked on the dead-letter stream, where an operator can replay it.
                    redis.opsForStream().acknowledge(stream, Streams.API_GROUP, message.getId());
                });
    }

    private void createGroup(String stream) {
        try {
            // XGROUP CREATE ... MKSTREAM: creates the stream too if nothing was published yet.
            redis.opsForStream().createGroup(stream, ReadOffset.latest(), Streams.API_GROUP);
        } catch (DataAccessException e) {
            log.debug("Group {} on {} already exists", Streams.API_GROUP, stream);
        }
    }

    @Override
    public void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @Override
    public boolean isRunning() {
        return container != null && container.isRunning();
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "local";
        }
    }
}

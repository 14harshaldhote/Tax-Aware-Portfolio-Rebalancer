package com.taxaware.rebalancer.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.quant.QuantDtos.Backtest;
import java.time.Duration;
import org.springframework.boot.autoconfigure.cache.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

/**
 * Redis-backed caches for results that are expensive to compute and change only when prices do.
 *
 * Each cache gets a typed JSON serializer, so entries are readable in redis-cli and survive a
 * redeploy (no Java serialization, no class names stored in the payload). A TTL bounds staleness
 * even if an eviction event is missed.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String BACKTEST = "backtest";

    @Bean
    RedisCacheManagerBuilderCustomizer cacheCustomizer(ObjectMapper objectMapper) {
        var backtest = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofHours(12))
                .prefixCacheNameWith("rebalancer:")
                .serializeValuesWith(SerializationPair.fromSerializer(
                        new Jackson2JsonRedisSerializer<>(objectMapper.copy(), Backtest.class)));
        return builder -> builder.withCacheConfiguration(BACKTEST, backtest);
    }
}

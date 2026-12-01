package com.taxaware.rebalancer.quant;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.common.ServiceUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.ConnectException;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;

/**
 * Circuit breaker and retry around every call to the quant engine.
 *
 * <p>Retry handles a blip: the engine restarting, or a 502/503/504 from a proxy. It retries only
 * when the request clearly never ran (connection refused) or the engine said "try again". A read
 * timeout is not retried: the solve may still be running, and sending it again doubles the load on an
 * engine that is already slow.
 *
 * <p>The circuit breaker handles an outage. When at least half of the last 20 calls failed, it
 * opens: calls fail at once with 503 for 30 s instead of each waiting for a timeout and tying up a
 * thread. It then lets three trial calls through; if they work, it closes again. A 404 is the
 * caller's mistake, not the engine's, so it never counts as a failure.
 *
 * <p>Used directly rather than through annotations, so it works the same under Spring AOT and in
 * plain unit tests. State and counts are exported to Prometheus
 * ({@code resilience4j_circuitbreaker_state{name="quant"}}).
 */
@Component
public class QuantResilience {

    static final String NAME = "quant";

    private final CircuitBreaker breaker;
    private final Retry retry;

    @Autowired
    public QuantResilience(ObjectProvider<MeterRegistry> meters,
                           @Value("${quant.resilience.max-attempts:3}") int maxAttempts,
                           @Value("${quant.resilience.backoff:200ms}") Duration backoff,
                           @Value("${quant.resilience.window:20}") int window,
                           @Value("${quant.resilience.minimum-calls:10}") int minimumCalls,
                           @Value("${quant.resilience.failure-rate:50}") float failureRate,
                           @Value("${quant.resilience.open-for:30s}") Duration openFor) {
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(window)
                .minimumNumberOfCalls(minimumCalls)
                .failureRateThreshold(failureRate)
                .waitDurationInOpenState(openFor)
                .permittedNumberOfCallsInHalfOpenState(3)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(QuantResilience::isEngineFailure)
                .build());
        RetryRegistry retries = RetryRegistry.of(RetryConfig.custom()
                .maxAttempts(Math.max(1, maxAttempts))
                .intervalFunction(IntervalFunction.ofExponentialBackoff(backoff, 2.0))
                .retryOnException(QuantResilience::isRetryable)
                .build());
        this.breaker = breakers.circuitBreaker(NAME);
        this.retry = retries.retry(NAME);
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(registry);
            TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(registry);
        }
    }

    /** No retry and a breaker that never opens: for unit tests of the HTTP mapping. */
    public static QuantResilience none() {
        return new QuantResilience(new ObjectProvider<>() {
            @Override
            public MeterRegistry getObject() {
                throw new UnsupportedOperationException();
            }

            @Override
            public MeterRegistry getIfAvailable() {
                return null;
            }
        }, 1, Duration.ofMillis(1), 100, 100, 100f, Duration.ofSeconds(1));
    }

    public <T> T call(Supplier<T> request) {
        Supplier<T> guarded = Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(breaker, request));
        try {
            return guarded.get();
        } catch (CallNotPermittedException e) {
            throw new ServiceUnavailableException("The quant engine is unavailable (circuit open after repeated failures);"
                    + " try again in about " + breaker.getCircuitBreakerConfig()
                    .getWaitIntervalFunctionInOpenState().apply(1) / 1000 + " seconds");
        }
    }

    public CircuitBreaker.State state() {
        return breaker.getState();
    }

    CircuitBreaker breaker() {
        return breaker;
    }

    /** Failures that say something about the engine's health (not 404s or bad input). */
    static boolean isEngineFailure(Throwable e) {
        if (e instanceof NotFoundException) {
            return false;
        }
        return e instanceof ResourceAccessException
                || (e instanceof QuantEngineException q && (q.status() == 0 || q.status() >= 500));
    }

    /** Safe to send again: the request never reached the engine, or the engine asked us to come back. */
    static boolean isRetryable(Throwable e) {
        if (e instanceof ResourceAccessException r) {
            return r.getCause() instanceof ConnectException;
        }
        return e instanceof QuantEngineException q && q.transientFailure();
    }
}

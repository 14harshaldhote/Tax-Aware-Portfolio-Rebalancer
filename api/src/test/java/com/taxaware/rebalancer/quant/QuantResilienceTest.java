package com.taxaware.rebalancer.quant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.common.ServiceUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.web.client.ResourceAccessException;

/** Which failures are retried, which open the breaker, and what the caller sees when it is open. */
class QuantResilienceTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    QuantResilience resilience(int attempts, int window, int minimumCalls) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("meters", meters);
        return new QuantResilience(beans.getBeanProvider(MeterRegistry.class), attempts, Duration.ofMillis(1),
                window, minimumCalls, 50f, Duration.ofSeconds(30));
    }

    @Test
    void connectionRefusedIsRetriedAndThenSucceeds() {
        var r = resilience(3, 20, 10);
        AtomicInteger calls = new AtomicInteger();
        String result = r.call(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new ResourceAccessException("refused", new ConnectException("Connection refused"));
            }
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(calls).hasValue(3);
    }

    @Test
    void aReadTimeoutIsNotRetriedBecauseTheSolveMayStillBeRunning() {
        var r = resilience(3, 20, 10);
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> r.call(() -> {
            calls.incrementAndGet();
            throw new ResourceAccessException("timeout", new SocketTimeoutException("Read timed out"));
        })).isInstanceOf(ResourceAccessException.class);
        assertThat(calls).hasValue(1);
    }

    @Test
    void only502503And504AreRetried() {
        var r = resilience(3, 20, 10);
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> r.call(() -> {
            calls.incrementAndGet();
            throw new QuantEngineException("boom", 500);
        })).isInstanceOf(QuantEngineException.class);
        assertThat(calls).hasValue(1);

        calls.set(0);
        assertThatThrownBy(() -> r.call(() -> {
            calls.incrementAndGet();
            throw new QuantEngineException("unavailable", 503);
        })).isInstanceOf(QuantEngineException.class);
        assertThat(calls).hasValue(3);
    }

    @Test
    void repeatedFailuresOpenTheCircuitAndLaterCallsFailFastWith503() {
        var r = resilience(1, 4, 4);
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> r.call(() -> {
                throw new QuantEngineException("down", 500);
            })).isInstanceOf(QuantEngineException.class);
        }
        assertThat(r.state()).isEqualTo(CircuitBreaker.State.OPEN);

        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> r.call(() -> calls.incrementAndGet()))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("circuit open");
        assertThat(calls).hasValue(0);   // the engine wasn't even asked
        assertThat(meters.find("resilience4j.circuitbreaker.state").tag("name", "quant").tag("state", "open")
                .gauge().value()).isEqualTo(1.0);
    }

    @Test
    void notFoundIsTheCallersProblemAndNeverOpensTheCircuit() {
        var r = resilience(1, 4, 4);
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> r.call(() -> {
                throw new NotFoundException("no such portfolio");
            })).isInstanceOf(NotFoundException.class);
        }
        assertThat(r.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}

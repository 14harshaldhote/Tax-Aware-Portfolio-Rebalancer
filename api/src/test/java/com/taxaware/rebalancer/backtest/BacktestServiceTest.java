package com.taxaware.rebalancer.backtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.events.StreamPublisher;
import com.taxaware.rebalancer.events.Streams;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.Backtest;
import com.taxaware.rebalancer.quant.QuantDtos.BacktestPoint;
import com.taxaware.rebalancer.quant.QuantDtos.BacktestStrategy;
import com.taxaware.rebalancer.quant.QuantDtos.BacktestTaxYear;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The backtest is cached in a real Redis: same inputs hit the cache, a price load clears it. */
class BacktestServiceTest extends IntegrationTestBase {

    @Autowired
    BacktestService service;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MockMvc mvc;

    @Autowired
    StreamPublisher publisher;

    @MockitoBean
    QuantClient quant;

    long portfolioId;

    @BeforeEach
    void setUp() {
        service.evictAll();
        portfolioId = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT u.id, 'Backtest test', b.id, 0 FROM app_user u, benchmark b WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class);
        when(quant.backtest(any())).thenReturn(sample(portfolioId));
    }

    @Test
    void sameInputsAreServedFromRedis() {
        Backtest first = service.run(portfolioId, 1.0, 21, 1_000_000, 5.0, "calendar");
        Backtest second = service.run(portfolioId, 1.0, 21, 1_000_000, 5.0, "calendar");

        verify(quant, times(1)).backtest(any());
        assertThat(second).isEqualTo(first);
        assertThat(redis.keys("rebalancer:backtest::" + portfolioId + ":*")).hasSize(1);
    }

    @Test
    void differentInputsAreSeparateEntries() {
        service.run(portfolioId, 1.0, 21, 1_000_000, 5.0, "calendar");
        service.run(portfolioId, 0.5, 21, 1_000_000, 5.0, "calendar");

        verify(quant, times(2)).backtest(any());
    }

    @Test
    void evictionForcesARecompute() {
        service.run(portfolioId, 1.0, 21, 1_000_000, 5.0, "calendar");
        service.evictAll();
        clearInvocations(quant);

        service.run(portfolioId, 1.0, 21, 1_000_000, 5.0, "calendar");

        verify(quant, times(1)).backtest(any());
    }

    @Test
    void aPricesLoadedEventOnTheStreamClearsTheCache() throws Exception {
        service.run(portfolioId, 1.0, 21, 1_000_000, 5.0, "calendar");
        assertThat(redis.keys("rebalancer:backtest::*")).isNotEmpty();

        publisher.publish(Streams.PRICES_LOADED, Map.of("rows", 100, "last_date", "2026-11-27", "source", "test"));

        long deadline = System.currentTimeMillis() + 10_000;
        while (!redis.keys("rebalancer:backtest::*").isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(redis.keys("rebalancer:backtest::*")).isEmpty();
    }

    @Test
    void unknownPortfolioIsNotCachedAndReturns404() throws Exception {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.run(999_999, 1.0, 21, 1_000_000, 5.0, "calendar"))
                .isInstanceOf(NotFoundException.class);
        assertThat(redis.keys("rebalancer:backtest::999999:*")).isEmpty();
    }

    @Test
    void endpointReturnsCamelCaseAndValidatesParameters() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/backtest", portfolioId).with(demoUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taxAlpha").value(0.012))
                .andExpect(jsonPath("$.taxAware.taxesPaid").value(-5000));
        mvc.perform(get("/api/v1/portfolios/{id}/backtest", portfolioId).param("rebalanceDays", "1").with(demoUser()))
                .andExpect(status().isBadRequest());
    }

    private static Backtest sample(long id) {
        var year = new BacktestTaxYear(2025, new BigDecimal("-1000"), BigDecimal.ZERO, new BigDecimal("-370"));
        var naive = new BacktestStrategy("naive", new BigDecimal("1100000"), new BigDecimal("8000"),
                new BigDecimal("1092000"), new BigDecimal("1000"), new BigDecimal("1091000"), 0.1, 0.003, 1.2, 900,
                new BigDecimal("-2000"), List.of(year), new BigDecimal("900"), 25, BigDecimal.ZERO);
        var aware = new BacktestStrategy("tax_aware", new BigDecimal("1100000"), new BigDecimal("-5000"),
                new BigDecimal("1105000"), new BigDecimal("9000"), new BigDecimal("1096000"), 0.1, 0.02, 2.0, 200,
                new BigDecimal("-40000"), List.of(year), new BigDecimal("300"), 25, BigDecimal.ZERO);
        return new Backtest(id, LocalDate.of(2024, 11, 14), LocalDate.of(2026, 11, 27), 2.0, 25, 1.0, 0.13, naive,
                aware, 0.0, 0.012, 0.003, "test", List.of(new BacktestPoint(LocalDate.of(2024, 11, 14),
                new BigDecimal("1000000"), new BigDecimal("1000000"))), 0, 0, "calendar");
    }
}

package com.taxaware.rebalancer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Boots the whole app against a real Postgres, so Flyway migrations and JPA mappings are tested together. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ApiApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void listsTheFiftyStockUniverse() throws Exception {
        mvc.perform(get("/api/v1/securities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(50))
                .andExpect(jsonPath("$[0].ticker").value("AAPL"));
    }

    @Test
    void benchmarkWeightsSumToOne() {
        BigDecimal total = jdbc.queryForObject("SELECT SUM(weight) FROM benchmark_weight", BigDecimal.class);
        assertThat(total).isBetween(new BigDecimal("0.99999999"), new BigDecimal("1.00000001"));
    }

    @Test
    void alphabetShareClassesShareAWashSaleGroup() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM security WHERE wash_sale_group = 'ALPHABET'", Integer.class);
        assertThat(count).isEqualTo(2);
    }

    @Test
    void exposesHealthAndOpenApi() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }
}

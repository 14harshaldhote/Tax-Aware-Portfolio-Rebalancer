package com.taxaware.rebalancer.ops;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.security.Role;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** API v2 paging, the operator endpoints and the metrics endpoint. */
@Transactional
class ScaleApiTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    long demo;
    long admin;
    long portfolio;

    @BeforeEach
    void setUp() {
        demo = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'demo@rebalancer.local'", Long.class);
        admin = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'admin@rebalancer.local'", Long.class);
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Paging test', b.id, 0 FROM benchmark b RETURNING id""", Long.class, demo);
        long aapl = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'AAPL'", Long.class);
        // 7 trades over 4 days, two of them on the same day: the cursor must break ties by id.
        String[] days = {"2026-01-05", "2026-01-06", "2026-01-06", "2026-01-07", "2026-01-08", "2026-01-08", "2026-01-08"};
        for (String d : days) {
            jdbc.update("""
                    INSERT INTO trade (portfolio_id, security_id, side, quantity, price, trade_date, reason)
                    VALUES (?, ?, 'BUY', 1, 100, ?::date, 'MANUAL')""", portfolio, aapl, d);
        }
    }

    @Test
    void cursorPagingWalksEveryTradeOnceNewestFirst() throws Exception {
        List<Long> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var request = get("/api/v2/portfolios/{id}/trades", portfolio).param("limit", "3").with(asUser(demo));
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            JsonNode page = json.readTree(mvc.perform(request).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            page.get("items").forEach(t -> seen.add(t.get("id").asLong()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(seen).hasSize(7).doesNotHaveDuplicates();
        List<Long> expected = jdbc.queryForList(
                "SELECT id FROM trade WHERE portfolio_id = ? ORDER BY trade_date DESC, id DESC", Long.class, portfolio);
        assertThat(seen).isEqualTo(expected);
    }

    @Test
    void aGarbageCursorIsA422AndOtherPeoplesTradesStayHidden() throws Exception {
        mvc.perform(get("/api/v2/portfolios/{id}/trades", portfolio).param("cursor", "not-a-cursor").with(asUser(demo)))
                .andExpect(status().isUnprocessableEntity());
        long stranger = jdbc.queryForObject("INSERT INTO app_user (email, password_hash) "
                + "VALUES ('paging-stranger@rebalancer.local', 'x') RETURNING id", Long.class);
        mvc.perform(get("/api/v2/portfolios/{id}/trades", portfolio).with(asUser(stranger)))
                .andExpect(status().isNotFound());
    }

    @Test
    void v2PortfolioListIsAPageEnvelope() throws Exception {
        mvc.perform(get("/api/v2/portfolios").param("size", "1").with(asUser(demo)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.totalItems").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
        // v1 is unchanged: still a bare array.
        mvc.perform(get("/api/v1/portfolios").with(asUser(demo)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void opsEndpointsAreAdminOnly() throws Exception {
        mvc.perform(get("/api/v1/ops/status").with(asUser(demo))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/ops/batch/rebalance-review").with(asUser(demo))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/ops/status").with(asUser(admin, Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quantCircuit").value("CLOSED"))
                .andExpect(jsonPath("$.outboxBacklog").value(notNullValue()))
                .andExpect(jsonPath("$.deadLetters['optimization.requested']").value(notNullValue()));
        mvc.perform(get("/api/v1/ops/batch-runs").with(asUser(admin, Role.ADMIN))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/ops/dead-letters/{s}", "nope").with(asUser(admin, Role.ADMIN)))
                .andExpect(status().isNotFound());
    }

    @Test
    void prometheusCanScrapeWithoutAToken() throws Exception {
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("rebalancer_outbox_backlog")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("resilience4j_circuitbreaker_state")));
        mvc.perform(get("/actuator/env")).andExpect(status().is(org.hamcrest.Matchers.oneOf(401, 404)));
    }

    private static <T> org.assertj.core.api.ListAssert<T> assertThat(List<T> list) {
        return org.assertj.core.api.Assertions.assertThat(list);
    }

    private static org.assertj.core.api.AbstractIntegerAssert<?> assertThat(int value) {
        return org.assertj.core.api.Assertions.assertThat(value);
    }
}

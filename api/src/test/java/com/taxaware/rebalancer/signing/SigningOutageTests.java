package com.taxaware.rebalancer.signing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/** Backup plan: when signing is down the trade still goes through, and its record is signed later. */
class SigningOutageTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    SignedRecordService records;

    @MockitoSpyBean
    LocalRecordSigner signer;

    @Test
    @DisplayName("Signing down: the trade is kept, its record waits as PENDING (503), and is signed once signing is back")
    void signingDownKeepsTheTradeAndSignsLater() throws Exception {
        long demo = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'demo@rebalancer.local'", Long.class);
        long portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Outage test', b.id, 10000 FROM benchmark b RETURNING id""", Long.class, demo);
        long pep = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'PEP'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 150, 150) ON CONFLICT DO NOTHING", pep);

        doThrow(new IllegalStateException("key vault unreachable")).when(signer).sign(any());
        String body = mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"securityId\": %d, \"quantity\": 1}".formatted(pep)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long trade = json.readTree(body).path("tradeId").asLong();
        assertThat(jdbc.queryForObject("SELECT status FROM signed_record WHERE subject = ?", String.class, "trade:" + trade))
                .isEqualTo("PENDING");
        mvc.perform(get("/api/v1/portfolios/{id}/trades/{t}/record", portfolio, trade).with(demoUser()))
                .andExpect(status().isServiceUnavailable());
        assertThat(records.retryPending()).isZero();   // still down: nothing signed, nothing lost

        doCallRealMethod().when(signer).sign(any());
        assertThat(records.retryPending()).isPositive();
        mvc.perform(get("/api/v1/portfolios/{id}/trades/{t}/record", portfolio, trade).with(demoUser()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("A PENDING record whose trade was edited before it got signed is not signed, and raises an alert")
    void aPendingRecordOverChangedDataIsNotSigned() throws Exception {
        long demo = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'demo@rebalancer.local'", Long.class);
        long portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Outage test 2', b.id, 10000 FROM benchmark b RETURNING id""", Long.class, demo);
        long pep = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'PEP'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 150, 150) ON CONFLICT DO NOTHING", pep);

        doThrow(new IllegalStateException("down")).when(signer).sign(any());
        String body = mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"securityId\": %d, \"quantity\": 1}".formatted(pep)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long trade = json.readTree(body).path("tradeId").asLong();
        jdbc.update("UPDATE trade SET quantity = 100 WHERE id = ?", trade);

        doCallRealMethod().when(signer).sign(any());
        records.retryPending();
        assertThat(jdbc.queryForObject("SELECT status FROM signed_record WHERE subject = ?", String.class, "trade:" + trade))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_event WHERE action = 'RECORD_CHECK_FAILED' AND details->>'subject' = ?""",
                Long.class, "trade:" + trade)).isPositive();
    }
}

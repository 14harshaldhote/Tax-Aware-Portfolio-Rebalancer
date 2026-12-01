package com.taxaware.rebalancer.analytics;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.CharityPlan;
import com.taxaware.rebalancer.quant.QuantDtos.DonationLot;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import com.taxaware.rebalancer.security.Role;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Analytics are proxied to the quant engine; exclusions live in Postgres. Both respect portfolio membership. */
@Transactional
class AnalyticsControllerTest extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @MockitoBean
    QuantClient quant;

    long demo;
    long viewer;
    long portfolio;
    long pep;
    long ko;

    @BeforeEach
    void setUp() {
        demo = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'demo@rebalancer.local'", Long.class);
        viewer = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'viewer@rebalancer.local'", Long.class);
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Analytics test', b.id, 10000 FROM benchmark b RETURNING id""", Long.class, demo);
        pep = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'PEP'", Long.class);
        ko = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'KO'", Long.class);
    }

    @Test
    void rebalanceCheckAndCharityComeFromTheEngine() throws Exception {
        when(quant.rebalanceCheck(portfolio)).thenReturn(new RebalanceCheck(portfolio, LocalDate.of(2026, 11, 27), true,
                List.of("tracking error 2.10% is above 1.50%"), 0.021, 0.012, "AAPL", new BigDecimal("-2500"), 0.01));
        when(quant.charity(any())).thenReturn(new CharityPlan(portfolio, LocalDate.of(2026, 11, 27),
                new BigDecimal("5000"), new BigDecimal("5000"), new BigDecimal("800"),
                List.of(new DonationLot(1, pep, "PEP", LocalDate.of(2020, 1, 2), new BigDecimal("30"),
                        new BigDecimal("5000"), new BigDecimal("4000"), new BigDecimal("800"))), "Give these lots"));

        mvc.perform(get("/api/v1/portfolios/{id}/rebalance-check", portfolio).with(asUser(demo)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shouldRebalance").value(true))
                .andExpect(jsonPath("$.maxDriftTicker").value("AAPL"));
        mvc.perform(get("/api/v1/portfolios/{id}/charity", portfolio).param("amount", "5000").with(asUser(demo)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lots[0].ticker").value("PEP"))
                .andExpect(jsonPath("$.taxAvoided").value(800));
        mvc.perform(get("/api/v1/portfolios/{id}/charity", portfolio).param("amount", "0").with(asUser(demo)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void someoneElsesPortfolioLooksLikeItDoesNotExist() throws Exception {
        long other = jdbc.queryForObject("""
                INSERT INTO app_user (email, password_hash) VALUES ('stranger@rebalancer.local', 'x') RETURNING id""",
                Long.class);
        mvc.perform(get("/api/v1/portfolios/{id}/rebalance-check", portfolio).with(asUser(other)))
                .andExpect(status().isNotFound());
    }

    @Test
    void exclusionsAreSetByTheOwnerAndReadableByStaff() throws Exception {
        String body = "{\"securityIds\": [%d, %d], \"reason\": \"Client ESG screen\"}".formatted(pep, ko);
        mvc.perform(put("/api/v1/portfolios/{id}/exclusions", portfolio).with(asUser(viewer, Role.VIEWER))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/portfolios/{id}/exclusions", portfolio).with(asUser(demo))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/v1/portfolios/{id}/exclusions", portfolio).with(asUser(viewer, Role.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reason").value("Client ESG screen"));
        Integer audited = jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'EXCLUSIONS_SET' "
                + "AND portfolio_id = ?", Integer.class, portfolio);
        org.assertj.core.api.Assertions.assertThat(audited).isEqualTo(1);
    }
}

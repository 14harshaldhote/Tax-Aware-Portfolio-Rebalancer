package com.taxaware.rebalancer.insight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import com.taxaware.rebalancer.quant.QuantEngineException;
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

/** This year's tax picture, the gains budget, the attention list, the household view and pre-trade checks. */
@Transactional
class InsightTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @MockitoBean
    QuantClient quant;

    long advisor;
    long approver;
    long portfolio;
    long aapl;
    long msft;

    @BeforeEach
    void setUp() {
        advisor = userId("advisor@rebalancer.local");
        approver = userId("approver@rebalancer.local");
        long chen = userId("chen@rebalancer.local");
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash, tax_rate_st, tax_rate_lt)
                SELECT ?, 'Insight test', b.id, 10000, 0.37, 0.20 FROM benchmark b RETURNING id""", Long.class, chen);
        aapl = security("AAPL");
        msft = security("MSFT");
        jdbc.update("INSERT INTO price_daily VALUES (?, current_date, 100, 100) ON CONFLICT DO NOTHING", aapl);
        jdbc.update("INSERT INTO price_daily VALUES (?, current_date, 100, 100) ON CONFLICT DO NOTHING", msft);
        long lot = jdbc.queryForObject("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, current_date - 400, 100, 90, 50) RETURNING id""", Long.class, portfolio, aapl);
        long trade = jdbc.queryForObject("""
                INSERT INTO trade (portfolio_id, security_id, side, quantity, price, trade_date, reason)
                VALUES (?, ?, 'SELL', 10, 100, current_date, 'HARVEST') RETURNING id""", Long.class, portfolio, aapl);
        // This year: $1,000 short-term gain, $300 short-term loss, $400 long-term loss of which $100 was disallowed.
        closure(trade, lot, "1000", "0", "ST");
        closure(trade, lot, "-300", "0", "ST");
        closure(trade, lot, "-400", "100", "LT");
        when(quant.rebalanceCheck(anyLong())).thenAnswer(inv -> new RebalanceCheck(inv.getArgument(0), LocalDate.now(),
                true, List.of(), 0.04, 0.02, "AAPL", new BigDecimal("-8000"), 0.05));
    }

    @Test
    void taxYearToDateNetsByTermAndValuesTheHarvest() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/tax-ytd", portfolio).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shortTermGains").value(1000.0))
                .andExpect(jsonPath("$.shortTermLosses").value(-300.0))
                .andExpect(jsonPath("$.longTermLosses").value(-300.0))
                .andExpect(jsonPath("$.netGains").value(400.0))
                .andExpect(jsonPath("$.lossesHarvested").value(600.0))
                // 300 x 37% + 300 x 20%
                .andExpect(jsonPath("$.estimatedTaxSaved").value(171.0))
                .andExpect(jsonPath("$.closures").value(3))
                .andExpect(jsonPath("$.budgetUsed").doesNotExist());
    }

    @Test
    void theGainBudgetIsSetAuditedAndValidated() throws Exception {
        mvc.perform(put("/api/v1/portfolios/{id}/gain-budget", portfolio).with(asUser(advisor, Role.ADVISOR))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"budget\": 500}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gainBudget").value(500))
                .andExpect(jsonPath("$.budgetUsed").value(0.8));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action = 'GAIN_BUDGET_SET' AND entity_id = ?",
                Integer.class, portfolio)).isEqualTo(1);
        mvc.perform(put("/api/v1/portfolios/{id}/gain-budget", portfolio).with(asUser(advisor, Role.ADVISOR))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"budget\": -1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/portfolios/{id}/gain-budget", portfolio).with(asUser(approver, Role.APPROVER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"budget\": 1}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void attentionListsWhatNeedsAPersonWorstFirst() throws Exception {
        jdbc.update("UPDATE portfolio SET gain_budget = 450 WHERE id = ?", portfolio);
        long run = completedRun(advisor, aapl);
        String mine = "$.items[?(@.portfolioId == " + portfolio + ")]";
        mvc.perform(get("/api/v1/attention").with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountsUnavailable").value(0))
                .andExpect(jsonPath("$.items[0].severity").value("CRITICAL"))
                .andExpect(jsonPath(mine + ".kind").value(org.hamcrest.Matchers.contains(
                        "APPROVAL", "TRACKING_ERROR", "HARVEST", "GAIN_BUDGET", "IDLE_CASH")))
                .andExpect(jsonPath(mine + ".link").value(org.hamcrest.Matchers.hasItem("/p/" + portfolio + "/runs/" + run)))
                .andExpect(jsonPath(mine + ".household").value(org.hamcrest.Matchers.everyItem(
                        org.hamcrest.Matchers.is("Chen Holdings"))));
    }

    @Test
    void anIraHasNoLossesToHarvest() throws Exception {
        jdbc.update("UPDATE portfolio SET account_type = 'IRA' WHERE id = ?", portfolio);
        mvc.perform(get("/api/v1/attention").with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.portfolioId == " + portfolio + ")].kind").value(
                        org.hamcrest.Matchers.contains("TRACKING_ERROR", "IDLE_CASH")));
    }

    @Test
    void attentionStillShowsDatabaseItemsWhenTheQuantEngineIsDown() throws Exception {
        when(quant.rebalanceCheck(anyLong())).thenThrow(new QuantEngineException("down"));
        completedRun(advisor, aapl);
        mvc.perform(get("/api/v1/attention").with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountsUnavailable").value(org.hamcrest.Matchers.greaterThan(0)))
                .andExpect(jsonPath("$.items[?(@.portfolioId == " + portfolio + ")].kind").value(
                        org.hamcrest.Matchers.contains("APPROVAL")));
    }

    @Test
    void aHouseholdIsReadOnItsOwnOr404() throws Exception {
        long household = jdbc.queryForObject("SELECT household_id FROM portfolio WHERE id = ?", Long.class, portfolio);
        mvc.perform(get("/api/v1/clients/{id}", household).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Chen Holdings"));
        mvc.perform(get("/api/v1/clients/{id}", 999_999).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isNotFound());
    }

    @Test
    void preTradeChecksPassForASecondApprover() throws Exception {
        jdbc.update("UPDATE portfolio SET gain_budget = 100000 WHERE id = ?", portfolio);
        long run = completedRun(advisor, msft);
        mvc.perform(get("/api/v1/optimizations/{id}/checks", run).with(asUser(approver, Role.APPROVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ready").value(true))
                .andExpect(jsonPath("$.checks[?(@.id == 'FOUR_EYES')].detail").value("Proposed by Maya Patel"))
                .andExpect(jsonPath("$.checks[?(@.id == 'BUDGET')].passed").value(true))
                .andExpect(jsonPath("$.checks[?(@.id == 'TRACKING')].passed").value(true));
    }

    @Test
    void preTradeChecksBlockTheProposerAndRestrictedBuys() throws Exception {
        jdbc.update("INSERT INTO portfolio_exclusion (portfolio_id, security_id) VALUES (?, ?)", portfolio, msft);
        long run = completedRun(advisor, msft);
        mvc.perform(get("/api/v1/optimizations/{id}/checks", run).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ready").value(false))
                .andExpect(jsonPath("$.checks[?(@.id == 'FOUR_EYES')].passed").value(false))
                .andExpect(jsonPath("$.checks[?(@.id == 'RESTRICTED')].detail").value("Restricted: MSFT"));
    }

    private long completedRun(long createdBy, long buy) {
        String result = """
                {"portfolio_id": %d, "as_of": "%s", "lambda_tax": 0.05, "status": "COMPLETED", "message": "ok",
                 "tracking_error_before": 0.05, "tracking_error_after": 0.02, "est_tax_cost": -370,
                 "realized_short_term": -1000, "realized_long_term": 0, "harvested_losses": -1000, "turnover": 0.1,
                 "cash_after": 1600, "sells": [],
                 "buys": [{"security_id": %d, "ticker": "X", "shares": 10, "price": 100, "amount": 1000}]}
                """.formatted(portfolio, LocalDate.now(), buy);
        return jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, result, created_by)
                VALUES (?, 'COMPLETED', 0.05, CAST(? AS jsonb), ?) RETURNING id
                """, Long.class, portfolio, result, createdBy);
    }

    private void closure(long trade, long lot, String gain, String disallowed, String term) {
        jdbc.update("""
                INSERT INTO lot_closure (trade_id, lot_id, quantity, cost_basis_per_share, proceeds_per_share,
                                         realized_gain, term, disallowed_loss)
                VALUES (?, ?, 1, 50, 100, ?::numeric, ?, ?::numeric)""", trade, lot, gain, term, disallowed);
    }

    private long security(String ticker) {
        return jdbc.queryForObject("SELECT id FROM security WHERE ticker = ?", Long.class, ticker);
    }

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }
}

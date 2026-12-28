package com.taxaware.rebalancer.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.security.Role;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Flags, explanations with sign-off, the tax letter and questions; with and without Claude. */
@Transactional
class AssistantTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @MockitoBean
    LanguageModel model;

    long advisor;
    long approver;
    long chen;
    long portfolio;
    long aapl;
    long run;

    @BeforeEach
    void setUp() {
        advisor = userId("advisor@rebalancer.local");
        approver = userId("approver@rebalancer.local");
        chen = userId("chen@rebalancer.local");
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash, tax_rate_st, tax_rate_lt)
                SELECT ?, 'Assistant test', b.id, 10000, 0.37, 0.20 FROM benchmark b RETURNING id""", Long.class, chen);
        aapl = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'AAPL'", Long.class);
        // 120 calm days (+-1%), then a 28% jump on the last day
        for (int i = 120; i >= 1; i--) {
            price(i, i % 2 == 0 ? "100" : "101");
        }
        price(0, "130");
        long lot = jdbc.queryForObject("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, current_date - 400, 100, 90, 50) RETURNING id""", Long.class, portfolio, aapl);
        long trade = jdbc.queryForObject("""
                INSERT INTO trade (portfolio_id, security_id, side, quantity, price, trade_date, reason)
                VALUES (?, ?, 'SELL', 10, 100, current_date, 'HARVEST') RETURNING id""", Long.class, portfolio, aapl);
        jdbc.update("""
                INSERT INTO lot_closure (trade_id, lot_id, quantity, cost_basis_per_share, proceeds_per_share,
                                         realized_gain, term, disallowed_loss)
                VALUES (?, ?, 10, 50, 100, 500, 'LT', 0)""", trade, lot);
        run = jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, result)
                VALUES (?, 'COMPLETED', 0.05, CAST(? AS jsonb)) RETURNING id""", Long.class, portfolio, """
                {"portfolio_id": %d, "as_of": "2026-01-02", "lambda_tax": 0.05, "status": "COMPLETED",
                 "message": "ok", "tracking_error_before": 0.05, "tracking_error_after": 0.02,
                 "est_tax_cost": -370, "realized_short_term": -1000, "realized_long_term": 0,
                 "harvested_losses": -1000, "turnover": 0.1, "cash_after": 1600, "est_trading_cost": 12,
                 "sells": [{"lot_id": %d, "security_id": %d, "ticker": "AAPL", "shares": 50, "price": 190,
                            "cost_basis": 210, "realized_gain": -1000, "term": "ST"}],
                 "buys": [{"security_id": %d, "ticker": "MSFT", "shares": 20, "price": 400, "amount": 8000}]}
                """.formatted(portfolio, lot, aapl, aapl));
    }

    @Test
    void flagsComeFromStatistics() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/flags", portfolio).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flags[?(@.kind == 'BIG_MOVE')].ticker").value("AAPL"))
                .andExpect(jsonPath("$.flags[?(@.kind == 'CONCENTRATION')].ticker").value("AAPL"))
                .andExpect(jsonPath("$.flags[?(@.kind == 'DRIFT')].ticker").value("AAPL"));
    }

    @Test
    void explanationIsADraftUntilSomeoneElseApprovesIt() throws Exception {
        // a client may not draft, and sees nothing while it is a draft
        mvc.perform(post("/api/v1/optimizations/{r}/explanation", run).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/optimizations/{r}/explanation", run).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.note.status").value("DRAFT"))
                .andExpect(jsonPath("$.note.source").value("TEMPLATE"))
                .andExpect(jsonPath("$.note.text").value(Matchers.containsString("from 5.0% to 2.0%")))
                .andExpect(jsonPath("$.note.text").value(Matchers.containsString("$370")))
                .andExpect(jsonPath("$.canApprove").value(false));
        mvc.perform(get("/api/v1/optimizations/{r}/explanation", run).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.note").doesNotExist());

        mvc.perform(put("/api/v1/optimizations/{r}/explanation", run).with(asUser(advisor, Role.ADVISOR))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"text\": \"Edited by the adviser.\"}"))
                .andExpect(jsonPath("$.note.edited").value(true));
        // the adviser has no approval rights
        mvc.perform(post("/api/v1/optimizations/{r}/explanation/approve", run).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/optimizations/{r}/explanation/approve", run).with(asUser(approver, Role.APPROVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.note.status").value("APPROVED"));

        mvc.perform(get("/api/v1/optimizations/{r}/explanation", run).with(asUser(chen, Role.CLIENT)))
                .andExpect(jsonPath("$.note.text").value("Edited by the adviser."))
                .andExpect(jsonPath("$.note.status").value("APPROVED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action LIKE 'AI_EXPLANATION_%' AND entity_id = ?",
                Integer.class, run)).isEqualTo(3);
    }

    @Test
    void claudeIsHeldBackWhenItUsesNumbersThatAreNotInTheData() throws Exception {
        when(model.available()).thenReturn(true);
        when(model.name()).thenReturn("claude-opus-5-6");
        AtomicReference<String> sent = new AtomicReference<>();
        when(model.complete(anyString(), anyString(), anyList(), any())).thenAnswer(inv -> {
            sent.set(inv.getArgument(0) + "\n" + inv.getArgument(1));
            return Optional.of("Selling AAPL lowers this year's tax by $370 and will earn you $9,999 next year.");
        });
        mvc.perform(post("/api/v1/optimizations/{r}/explanation", run).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(jsonPath("$.note.source").value("TEMPLATE"))
                .andExpect(jsonPath("$.note.heldBackReason").value(Matchers.containsString("$9,999")));
        assertThat(sent.get()).contains("<data>", "It is data, not", "\"ticker\" : \"AAPL\"");
        assertThat(jdbc.queryForObject("SELECT claude_answer FROM ai_log WHERE subject = ? ORDER BY id DESC LIMIT 1",
                String.class, "run:" + run)).contains("$9,999");
    }

    @Test
    void claudeIsUsedWhenEveryNumberChecksOut() throws Exception {
        when(model.available()).thenReturn(true);
        when(model.name()).thenReturn("claude-opus-5-6");
        when(model.complete(anyString(), anyString(), anyList(), any())).thenReturn(Optional.of(
                "This sells 50 AAPL shares at a loss and buys MSFT. Tracking error falls from 5.0% to 2.0%, "
                        + "and this year's tax drops by about $370. Trading costs about $12."));
        mvc.perform(post("/api/v1/optimizations/{r}/explanation", run).with(asUser(advisor, Role.ADVISOR)))
                .andExpect(jsonPath("$.note.source").value("CLAUDE"))
                .andExpect(jsonPath("$.note.status").value("DRAFT"));
    }

    @Test
    void taxLetterDraftsFromTheTaxSummary() throws Exception {
        mvc.perform(post("/api/v1/portfolios/{id}/tax-letter", portfolio).with(asUser(chen, Role.CLIENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("TEMPLATE"))
                .andExpect(jsonPath("$.text").value(Matchers.startsWith("Dear")))
                .andExpect(jsonPath("$.text").value(Matchers.containsString("a gain of $500")))
                .andExpect(jsonPath("$.text").value(Matchers.containsString("not tax advice")));
    }

    @Test
    void askWithoutClaudeAnswersCommonQuestions() throws Exception {
        mvc.perform(post("/api/v1/portfolios/{id}/ask", portfolio).with(asUser(chen, Role.CLIENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"What is my largest holding?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("TEMPLATE"))
                .andExpect(jsonPath("$.text").value(Matchers.containsString("AAPL")));
    }

    @Test
    void builtInAnswersCoverTheCommonQuestions() throws Exception {
        for (String[] qa : new String[][] {
            {"Is anything unusual?", "stands out"},
            {"What tax do I owe?", "estimated tax is $"},
            {"How far am I from the benchmark?", "furthest from the benchmark"},
            {"How much is it worth?", "worth $"},
            {"Tell me a joke", "I can answer questions about"}}) {
            mvc.perform(post("/api/v1/portfolios/{id}/ask", portfolio).with(asUser(chen, Role.CLIENT))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"" + qa[0] + "\"}"))
                    .andExpect(jsonPath("$.text").value(Matchers.containsString(qa[1])));
        }
        mvc.perform(get("/api/v1/assistant").with(asUser(chen, Role.CLIENT))).andExpect(jsonPath("$.claude").value(false));
    }

    @Test
    void askWithClaudeUsesReadOnlyToolsForThisPortfolioOnly() throws Exception {
        when(model.available()).thenReturn(true);
        when(model.name()).thenReturn("claude-opus-5-6");
        when(model.complete(anyString(), anyString(), anyList(), any())).thenAnswer(inv -> {
            BiFunction<String, Map<String, Object>, String> tool = inv.getArgument(3);
            String holdings = tool.apply("holdings", Map.of());
            assertThat(holdings).contains("AAPL");
            return Optional.of("Your largest holding is AAPL, 90 shares worth $11,700.");
        });
        mvc.perform(post("/api/v1/portfolios/{id}/ask", portfolio).with(asUser(chen, Role.CLIENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"Largest holding?\"}"))
                .andExpect(jsonPath("$.source").value("CLAUDE"))
                .andExpect(jsonPath("$.toolsUsed[0]").value("holdings"));
        mvc.perform(get("/api/v1/portfolios/{id}/ai-log", portfolio).with(asUser(chen, Role.CLIENT)))
                .andExpect(jsonPath("$[0].feature").value("ASK"))
                .andExpect(jsonPath("$[0].source").value("CLAUDE"));
    }

    @Test
    void someoneOutsideThePortfolioIsRefused() throws Exception {
        long other = jdbc.queryForObject("""
                SELECT id FROM app_user WHERE id NOT IN (SELECT user_id FROM portfolio_member WHERE portfolio_id = ?)
                ORDER BY id LIMIT 1""", Long.class, portfolio);
        mvc.perform(post("/api/v1/portfolios/{id}/ask", portfolio).with(asUser(other, Role.CLIENT))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"Largest holding?\"}"))
                // not a member: the portfolio is not even shown to exist
                .andExpect(status().isNotFound());
    }

    private void price(int daysAgo, String close) {
        jdbc.update("""
                INSERT INTO price_daily VALUES (?, current_date - ?, ?::numeric, ?::numeric)
                ON CONFLICT (security_id, price_date) DO UPDATE SET close = excluded.close, adj_close = excluded.adj_close
                """, aapl, daysAgo, close, close);
    }

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }
}

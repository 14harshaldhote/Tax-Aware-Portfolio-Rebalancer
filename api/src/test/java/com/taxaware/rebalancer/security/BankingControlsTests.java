package com.taxaware.rebalancer.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.audit.AuditService;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Roles, maker-checker, audit chain, idempotency, refresh/logout and field encryption, end to end. */
@Transactional
class BankingControlsTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    AuditService audit;

    @Autowired
    FieldCipher cipher;

    long demo;
    long approver;
    long viewer;
    long advisor;
    long portfolio;
    long pep;

    @BeforeEach
    void setUp() {
        demo = userId("demo@rebalancer.local");
        approver = userId("approver@rebalancer.local");
        viewer = userId("viewer@rebalancer.local");
        advisor = userId("advisor@rebalancer.local");
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Controls test', b.id, 10000 FROM benchmark b RETURNING id""", Long.class, demo);
        pep = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'PEP'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 150, 150) ON CONFLICT DO NOTHING", pep);
    }

    // ------------------------------------------------------------------ roles and membership

    @Test
    void staffAreMembersOfNewPortfoliosAutomatically() throws Exception {
        mvc.perform(get("/api/v1/portfolios").with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == %d)]".formatted(portfolio)).exists());
        mvc.perform(get("/api/v1/portfolios/{id}", portfolio).with(asUser(viewer, Role.VIEWER)))
                .andExpect(status().isOk());
    }

    @Test
    void aViewerCanReadButNotTrade() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/holdings", portfolio).with(asUser(viewer, Role.VIEWER)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(asUser(viewer, Role.VIEWER))
                        .contentType(MediaType.APPLICATION_JSON).content(buy(1)))
                .andExpect(status().isForbidden());
    }

    @Test
    void aClientCannotApproveAndAnApproverCannotTrade() throws Exception {
        long run = completedRun(advisor);
        mvc.perform(post("/api/v1/optimizations/{id}/approve", run).with(demoUser()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(asUser(approver, Role.APPROVER))
                        .contentType(MediaType.APPLICATION_JSON).content(buy(1)))
                .andExpect(status().isForbidden());
    }

    @Test
    void onlyAnAdminCanVerifyTheAuditChain() throws Exception {
        mvc.perform(get("/api/v1/admin/audit/verify").with(demoUser())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/audit/verify").with(asUser(userId("admin@rebalancer.local"), Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));
    }

    // ------------------------------------------------------------------ maker-checker

    @Test
    void theMakerCannotDecideTheirOwnProposal() throws Exception {
        // Even holding the APPROVER role, the person who asked for the proposal can't sign it off.
        long run = completedRun(approver);
        mvc.perform(post("/api/v1/optimizations/{id}/reject", run).with(asUser(approver, Role.APPROVER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Four-eyes")));
        assertThat(jdbc.queryForObject("SELECT status FROM optimization_run WHERE id = ?", String.class, run))
                .isEqualTo("COMPLETED");
    }

    @Test
    void aDifferentApproverCanDecideAndIsRecorded() throws Exception {
        long run = completedRun(demo);
        mvc.perform(post("/api/v1/optimizations/{id}/reject", run).with(asUser(approver, Role.APPROVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.createdBy").value(demo))
                .andExpect(jsonPath("$.decidedBy").value(approver));
        assertThat(jdbc.queryForObject(
                "SELECT actor_id FROM audit_event WHERE action = 'REJECTED' AND entity_id = ?", Long.class, run))
                .isEqualTo(approver);
    }

    @Test
    void theDatabaseItselfRefusesASelfApproval() {
        long run = completedRun(demo);
        assertThatThrownBy(() -> jdbc.update("UPDATE optimization_run SET decided_by = created_by WHERE id = ?", run))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("run_four_eyes");
    }

    // ------------------------------------------------------------------ audit trail

    @Test
    void auditRowsCannotBeChangedAndTamperingIsDetected() {
        audit.record("TEST_EVENT", "portfolio", portfolio, portfolio, Map.of("n", 1));
        audit.record("TEST_EVENT", "portfolio", portfolio, portfolio, Map.of("n", 2));
        assertThat(audit.verify().valid()).isTrue();

        // Someone with superuser rights switches the guard off and edits history: the chain gives it away.
        long first = jdbc.queryForObject(
                "SELECT MIN(id) FROM audit_event WHERE action = 'TEST_EVENT' AND portfolio_id = ?", Long.class, portfolio);
        jdbc.execute("ALTER TABLE audit_event DISABLE TRIGGER audit_no_update");
        jdbc.update("UPDATE audit_event SET details = '{\"n\": 99}' WHERE id = ?", first);
        jdbc.execute("ALTER TABLE audit_event ENABLE TRIGGER audit_no_update");

        AuditService.Verification v = audit.verify();
        assertThat(v.valid()).isFalse();
        assertThat(v.firstBrokenId()).isEqualTo(first);

        // With the guard on, nobody can delete (last: the error aborts the test transaction).
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_event WHERE portfolio_id = ?", portfolio))
                .hasMessageContaining("append-only");
    }

    @Test
    void everyTradeWritesAnAuditEventWithItsActor() throws Exception {
        mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON).content(buy(2)))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/portfolios/{id}/audit", portfolio).with(asUser(viewer, Role.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("TRADE_BUY"))
                .andExpect(jsonPath("$[0].actorId").value(demo));
        assertThat(jdbc.queryForObject("SELECT executed_by FROM trade WHERE portfolio_id = ?", Long.class, portfolio))
                .isEqualTo(demo);
    }

    // ------------------------------------------------------------------ idempotency

    @Test
    void aRetriedPostWithTheSameKeyTradesOnce() throws Exception {
        String first = mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(demoUser())
                        .header("Idempotency-Key", "buy-1").contentType(MediaType.APPLICATION_JSON).content(buy(3)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String retry = mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(demoUser())
                        .header("Idempotency-Key", "buy-1").contentType(MediaType.APPLICATION_JSON).content(buy(3)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat(retry).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE portfolio_id = ?", Integer.class, portfolio))
                .isEqualTo(1);

        // Same key, different request: a client bug, refused.
        mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(demoUser())
                        .header("Idempotency-Key", "buy-1").contentType(MediaType.APPLICATION_JSON).content(buy(4)))
                .andExpect(status().isUnprocessableEntity());
        // Keys are per user: another user's identical key is a separate request.
        mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(asUser(advisor, Role.ADVISOR))
                        .header("Idempotency-Key", "buy-1").contentType(MediaType.APPLICATION_JSON).content(buy(3)))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
    }

    // ------------------------------------------------------------------ tokens

    @Test
    void refreshRotatesAndReusingAnOldRefreshTokenKillsTheFamily() throws Exception {
        JsonNode login = login("demo@rebalancer.local");
        assertThat(login.get("roles").get(0).asText()).isEqualTo("CLIENT");
        String r1 = login.get("refreshToken").asText();

        JsonNode second = refresh(r1, 200);
        String r2 = second.get("refreshToken").asText();
        assertThat(r2).isNotEqualTo(r1);
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + second.get("token").asText()))
                .andExpect(status().isOk());

        refresh(r1, 401);   // r1 was already used: treated as stolen
        refresh(r2, 401);   // ...so the whole login is signed out, including the latest token
    }

    @Test
    void logoutRevokesTheAccessTokenAtOnce() throws Exception {
        JsonNode login = login("viewer@rebalancer.local");
        String access = login.get("token").asText();
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("VIEWER"));

        mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\": \"%s\"}".formatted(login.get("refreshToken").asText())))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isUnauthorized());
        refresh(login.get("refreshToken").asText(), 401);
    }

    // ------------------------------------------------------------------ encrypted field

    @Test
    void accountNumberIsStoredEncryptedAndShownMasked() throws Exception {
        mvc.perform(put("/api/v1/portfolios/{id}/account-number", portfolio).with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"accountNumber\": \"NT-123456789\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountNumber").value("••••6789"));

        String stored = jdbc.queryForObject("SELECT account_number_enc FROM portfolio WHERE id = ?", String.class,
                portfolio);
        assertThat(stored).startsWith("v1:").doesNotContain("123456789");
        assertThat(cipher.decrypt(stored)).isEqualTo("NT-123456789");
        assertThat(cipher.encrypt("NT-123456789")).isNotEqualTo(stored);   // fresh IV every time

        // Flip one character of the ciphertext: GCM's tag makes decryption fail rather than return garbage.
        char c = stored.charAt(10);
        String tampered = stored.substring(0, 10) + (c == 'A' ? 'B' : 'A') + stored.substring(11);
        assertThatThrownBy(() -> cipher.decrypt(tampered)).hasMessageContaining("Decryption failed");
    }

    // ------------------------------------------------------------------ helpers

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }

    private long completedRun(long createdBy) {
        return jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, created_by) VALUES (?, 'COMPLETED', 0.05, ?)
                RETURNING id""", Long.class, portfolio, createdBy);
    }

    private String buy(int shares) {
        return "{\"securityId\": %d, \"quantity\": %d}".formatted(pep, shares);
    }

    private JsonNode login(String email) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"%s\", \"password\": \"demo1234\"}".formatted(email)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private JsonNode refresh(String token, int expected) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\": \"%s\"}".formatted(token)))
                .andExpect(status().is(expected))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }
}

package com.taxaware.rebalancer.signing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.security.Role;
import com.taxaware.rebalancer.signing.tool.RecordTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The attacks from the plan, against the real API and a real Postgres. Not @Transactional: each
 * request commits as it would in production, and every test works on its own new portfolio.
 * "Someone with database superuser rights" is simulated by switching the append-only trigger off.
 */
class SignedRecordsTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    @Autowired
    SignedRecordService records;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate tx;

    long demo;
    long approver;
    long advisor;
    long admin;
    long portfolio;
    long pep;

    @BeforeEach
    void setUp() {
        // A fresh client per test: new portfolios join their owner's household, and reports cover the whole
        // household, so sharing the demo client would let one test's tampering block another's report.
        demo = jdbc.queryForObject("INSERT INTO app_user (email, password_hash) VALUES (?, 'x') RETURNING id",
                Long.class, "records-" + System.nanoTime() + "@example.com");
        jdbc.update("INSERT INTO user_role (user_id, role) VALUES (?, 'CLIENT')", demo);
        approver = userId("approver@rebalancer.local");
        advisor = userId("advisor@rebalancer.local");
        admin = userId("admin@rebalancer.local");
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Signed records test', b.id, 100000 FROM benchmark b RETURNING id""", Long.class, demo);
        pep = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'PEP'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 150, 150) ON CONFLICT DO NOTHING", pep);
    }

    @Test
    @DisplayName("A real record passes: on the server, with the published key, and in the offline checker")
    void aRealRecordPasses() throws Exception {
        long trade = buy(3);
        JsonNode record = record(trade, 200);
        assertThat(record.path("status").asText()).isEqualTo("SIGNED");
        assertThat(record.path("algorithm").asText()).isEqualTo("ML-DSA-65+ED25519");
        assertThat(record.path("content").path("quantity").asText()).isEqualTo("3");
        assertThat(record.path("content").path("price").asText()).isEqualTo("150");

        // The public key download needs no sign-in and has no private material in it.
        String keys = mvc.perform(get("/api/v1/signing-keys")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(keys).doesNotContain("privateKey").contains(record.path("keyId").asText());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = RecordTool.verify(record.toString(), keys, new PrintStream(out, true, StandardCharsets.UTF_8));
        assertThat(code).as(out.toString(StandardCharsets.UTF_8)).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).startsWith("VALID");
    }

    @Test
    @DisplayName("One changed byte in the payload fails, and the failure is audited as an alert")
    void oneChangedByteFails() throws Exception {
        long trade = buy(2);
        asSuperuser("UPDATE signed_record SET payload = overlay(payload placing 'X'::bytea from 30 for 1) "
                + "WHERE subject = 'trade:" + trade + "'");
        mvc.perform(get("/api/v1/portfolios/{id}/trades/{t}/record", portfolio, trade).with(owner()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("integrity check")));
        assertThat(alerts("trade:" + trade)).isPositive();
    }

    @Test
    @DisplayName("A signature from an attacker's own key fails, and so does a key id the configuration doesn't know")
    void wrongKeyFails() throws Exception {
        long trade = buy(2);
        // The attacker edits the amount and re-signs with their own ML-DSA key: it isn't a trusted key.
        byte[] payload = jdbc.queryForObject("SELECT payload FROM signed_record WHERE subject = ?", byte[].class,
                "trade:" + trade);
        byte[] forged = new String(payload, StandardCharsets.UTF_8).replace("\"quantity\":\"2\"", "\"quantity\":\"20\"")
                .getBytes(StandardCharsets.UTF_8);
        KeyPair attacker = RecordCrypto.generate("ML-DSA-65");
        byte[] signature = RecordCrypto.sign("ML-DSA-65", attacker.getPrivate(), forged);
        jdbc.execute("ALTER TABLE signed_record DISABLE TRIGGER signed_record_append_only");
        jdbc.update("UPDATE signed_record SET payload = ?, signature = ? WHERE subject = ?", forged, signature,
                "trade:" + trade);
        jdbc.execute("ALTER TABLE signed_record ENABLE TRIGGER signed_record_append_only");
        record(trade, 409);

        // Swapping in their own key id doesn't help: public keys come from configuration, not the database.
        asSuperuser("UPDATE signed_record SET key_id = 'attacker' WHERE subject = 'trade:" + trade + "'");
        record(trade, 409);
    }

    @Test
    @DisplayName("A deleted record means no signature: the report is refused and the gap in record numbers shows")
    void aMissingRecordFailsAndLeavesAGap() throws Exception {
        long trade = buy(2);
        long number = jdbc.queryForObject("SELECT record_number FROM signed_record WHERE subject = ?", Long.class,
                "trade:" + trade);
        asSuperuser("DELETE FROM signed_record WHERE subject = 'trade:" + trade + "'");
        record(trade, 409);
        mvc.perform(get("/api/v1/portfolios/{id}/tax-summary", portfolio).with(owner())).andExpect(status().isConflict());

        JsonNode report = integrity();
        assertThat(report.path("valid").asBoolean()).isFalse();
        assertThat(report.path("firstMissingNumbers").toString()).contains(String.valueOf(number));
        assertThat(report.path("problems").toString()).contains("trade:" + trade);
    }

    @Test
    @DisplayName("A valid record copied onto another trade fails: the trade id is inside what was signed")
    void aRecordMovedToAnotherTradeFails() throws Exception {
        long cheap = buy(1);
        long other = buy(1);
        asSuperuser("""
                UPDATE signed_record o SET payload = c.payload, signature = c.signature, key_id = c.key_id
                FROM signed_record c WHERE o.subject = 'trade:%d' AND c.subject = 'trade:%d'""".formatted(other, cheap));
        record(cheap, 200);
        record(other, 409);
    }

    @Test
    @DisplayName("A price edited directly in Postgres blocks the tax report and the download")
    void anAmountEditedInTheDatabaseBlocksTheReport() throws Exception {
        long trade = buy(4);
        mvc.perform(get("/api/v1/portfolios/{id}/tax-summary", portfolio).with(owner())).andExpect(status().isOk());
        jdbc.update("UPDATE trade SET price = 1.50 WHERE id = ?", trade);   // the app's own account can do this
        mvc.perform(get("/api/v1/portfolios/{id}/tax-summary", portfolio).with(owner()))
                .andExpect(status().isConflict());
        record(trade, 409);
        assertThat(alerts("trade:" + trade)).isPositive();
    }

    @Test
    @DisplayName("Another user's record is refused, as if it didn't exist")
    void anotherUsersRecordIsRefused() throws Exception {
        long trade = buy(1);
        long stranger = jdbc.queryForObject("INSERT INTO app_user (email, password_hash) VALUES (?, 'x') RETURNING id",
                Long.class, "stranger-" + System.nanoTime() + "@example.com");
        mvc.perform(get("/api/v1/portfolios/{id}/trades/{t}/record", portfolio, trade).with(asUser(stranger, Role.CLIENT)))
                .andExpect(status().isNotFound());
        // Asking for the trade under one's own portfolio doesn't work either.
        long own = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Stranger', b.id, 0 FROM benchmark b RETURNING id""", Long.class, stranger);
        mvc.perform(get("/api/v1/portfolios/{id}/trades/{t}/record", own, trade).with(asUser(stranger, Role.CLIENT)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("An approval is signed with its maker and checker; changing the approver in Postgres is caught")
    void aSwappedApproverIsCaught() throws Exception {
        long run = jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, created_by, result)
                VALUES (?, 'COMPLETED', 0.05, ?, CAST(? AS jsonb)) RETURNING id""", Long.class, portfolio, advisor,
                "{\"sells\": [], \"buys\": [{\"security_id\": %d, \"ticker\": \"PEP\", \"shares\": 2, \"price\": 150, \"amount\": 300}]}"
                        .formatted(pep));
        mvc.perform(post("/api/v1/optimizations/{id}/approve", run).with(asUser(approver, Role.APPROVER)))
                .andExpect(status().isOk());
        JsonNode record = json.readTree(mvc.perform(get("/api/v1/optimizations/{id}/record", run).with(owner()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(record.path("content").path("proposedBy").asLong()).isEqualTo(advisor);
        assertThat(record.path("content").path("approvedBy").asLong()).isEqualTo(approver);
        assertThat(record.path("content").path("tradeIds")).hasSize(1);

        jdbc.update("UPDATE optimization_run SET decided_by = ? WHERE id = ?", admin, run);
        mvc.perform(get("/api/v1/optimizations/{id}/record", run).with(owner())).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/portfolios/{id}/tax-summary", portfolio).with(owner())).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("A finished year's tax statement is signed once, downloads while the ledger is intact, and not after")
    void aTaxStatementIsCheckedAgainstTheLedger() throws Exception {
        // A 2025 sale loaded from another system (imported trades aren't signed, but the statement over them is).
        long lot = jdbc.queryForObject("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, DATE '2024-02-01', 10, 0, 100) RETURNING id""", Long.class, portfolio, pep);
        long trade = jdbc.queryForObject("""
                INSERT INTO trade (portfolio_id, security_id, side, quantity, price, trade_date, reason)
                VALUES (?, ?, 'SELL', 10, 130, DATE '2025-06-02', 'REBALANCE') RETURNING id""", Long.class, portfolio, pep);
        long closure = jdbc.queryForObject("""
                INSERT INTO lot_closure (trade_id, lot_id, quantity, cost_basis_per_share, proceeds_per_share, realized_gain, term)
                VALUES (?, ?, 10, 100, 130, 300, 'LT') RETURNING id""", Long.class, trade, lot);

        mvc.perform(post("/api/v1/portfolios/{id}/tax-statements/2026", portfolio).with(owner()))
                .andExpect(status().isUnprocessableEntity());   // the year isn't over
        mvc.perform(post("/api/v1/portfolios/{id}/tax-statements/2025", portfolio).with(owner()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content.longTerm").value("300"));
        mvc.perform(post("/api/v1/portfolios/{id}/tax-statements/2025", portfolio).with(owner()))
                .andExpect(status().isConflict());               // once only
        mvc.perform(get("/api/v1/portfolios/{id}/tax-statements/2025", portfolio).with(owner()))
                .andExpect(status().isOk());

        jdbc.update("UPDATE lot_closure SET realized_gain = -300 WHERE id = ?", closure);   // turn the gain into a loss
        mvc.perform(get("/api/v1/portfolios/{id}/tax-statements/2025", portfolio).with(owner()))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("An audit checkpoint catches a chain that was edited and then re-hashed to look whole")
    void anAuditCheckpointCatchesARebuiltChain() throws Exception {
        buy(1);   // guarantees at least one audit event
        JsonNode checkpoint = json.readTree(mvc.perform(post("/api/v1/admin/audit/checkpoints").with(asUser(admin, Role.ADMIN)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long last = checkpoint.path("content").path("lastEventId").asLong();
        mvc.perform(post("/api/v1/admin/audit/checkpoints").with(owner())).andExpect(status().isForbidden());

        // A superuser rewrites the checkpointed event and recomputes its hash: only the signed checkpoint notices.
        // Done in one transaction that is rolled back afterwards, so the shared audit trail stays whole for the
        // other test classes. session_replication_role = replica is how a superuser skips the append-only trigger.
        tx.executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("UPDATE audit_event SET hash = md5(hash) || md5(hash) WHERE id = ?", last);
            jdbc.execute("SET LOCAL session_replication_role = origin");
            assertThat(records.integrity().problems()).anySatisfy(p -> assertThat(p.subject()).isEqualTo("audit:" + last));
            status.setRollbackOnly();
        });
    }

    @Test
    @DisplayName("Only an admin sees the integrity report")
    void onlyAnAdminSeesTheIntegrityReport() throws Exception {
        mvc.perform(get("/api/v1/admin/integrity").with(asUser(approver, Role.APPROVER))).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Signed records can't be changed or deleted with the append-only trigger on")
    void recordsAreAppendOnly() throws Exception {
        long trade = buy(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "UPDATE signed_record SET signature = signature WHERE subject = ?", "trade:" + trade))
                .hasMessageContaining("cannot be changed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM signed_record WHERE subject = ?", "trade:" + trade))
                .hasMessageContaining("append-only");
    }

    // ------------------------------------------------------------------ helpers

    private org.springframework.test.web.servlet.request.RequestPostProcessor owner() {
        return asUser(demo, Role.CLIENT);
    }

    private long buy(int shares) throws Exception {
        String body = mvc.perform(post("/api/v1/portfolios/{id}/trades/buy", portfolio).with(owner())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"securityId\": %d, \"quantity\": %d}".formatted(pep, shares)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("tradeId").asLong();
    }

    private JsonNode record(long trade, int expected) throws Exception {
        String body = mvc.perform(get("/api/v1/portfolios/{id}/trades/{t}/record", portfolio, trade).with(owner()))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private JsonNode integrity() throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/admin/integrity").with(asUser(admin, Role.ADMIN)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private void asSuperuser(String sql) {
        jdbc.execute("ALTER TABLE signed_record DISABLE TRIGGER signed_record_append_only");
        try {
            jdbc.execute(sql);
        } finally {
            jdbc.execute("ALTER TABLE signed_record ENABLE TRIGGER signed_record_append_only");
        }
    }

    private long alerts(String subject) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_event WHERE action = 'RECORD_CHECK_FAILED' AND details->>'subject' = ?""",
                Long.class, subject);
    }

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }
}

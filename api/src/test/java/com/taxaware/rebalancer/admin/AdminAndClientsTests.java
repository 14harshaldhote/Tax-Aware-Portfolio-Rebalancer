package com.taxaware.rebalancer.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.security.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** User administration (admin only), the client book and the value history, end to end. */
@Transactional
class AdminAndClientsTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    long admin;
    long chen;
    long advisor;
    long portfolio;

    @BeforeEach
    void setUp() {
        admin = userId("admin@rebalancer.local");
        chen = userId("chen@rebalancer.local");
        advisor = userId("advisor@rebalancer.local");
        portfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Founder test', b.id, 1000 FROM benchmark b RETURNING id""", Long.class, chen);
        long aapl = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'AAPL'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 100, 100) ON CONFLICT DO NOTHING", aapl);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-05', 110, 110) ON CONFLICT DO NOTHING", aapl);
        jdbc.update("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, DATE '2025-01-02', 10, 10, 50)""", portfolio, aapl);
    }

    @Test
    void onlyAnAdminSeesUsersAndRoles() throws Exception {
        mvc.perform(get("/api/v1/admin/users").with(asUser(admin, Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.email == 'chen@rebalancer.local')].household").value("Chen Holdings"))
                .andExpect(jsonPath("$[?(@.email == 'chen@rebalancer.local')].fullName").value("Robert Chen"));
        mvc.perform(get("/api/v1/admin/roles").with(asUser(admin, Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.role == 'ADMIN')].permissions[3]").value("ADMINISTER"));
        mvc.perform(get("/api/v1/admin/users").with(asUser(advisor, Role.ADVISOR))).andExpect(status().isForbidden());
    }

    @Test
    void rolesAreReplacedAndAudited() throws Exception {
        mvc.perform(put("/api/v1/admin/users/{id}/roles", chen).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"CLIENT\",\"VIEWER\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(2));
        Integer audited = jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE action = 'ROLES_CHANGED' AND entity_id = ?", Integer.class, chen);
        org.assertj.core.api.Assertions.assertThat(audited).isEqualTo(1);
    }

    @Test
    void rolesCannotBeEmptyAndAnAdminCannotDemoteThemself() throws Exception {
        mvc.perform(put("/api/v1/admin/users/{id}/roles", chen).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[]}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(put("/api/v1/admin/users/{id}/roles", admin).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"VIEWER\"]}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(put("/api/v1/admin/users/{id}/roles", 999_999).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"VIEWER\"]}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void theClientBookGroupsAccountsByHousehold() throws Exception {
        mvc.perform(get("/api/v1/clients").with(asUser(advisor, Role.ADVISOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.name == 'Chen Holdings')].segment").value("Founder"))
                .andExpect(jsonPath("$[?(@.name == 'Chen Holdings')].accounts[0].name").value("Founder test"));
        // A client sees only their own household.
        mvc.perform(get("/api/v1/clients").with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/v1/clients").with(asUser(admin, Role.VIEWER)))
                .andExpect(status().isOk());
    }

    @Test
    void historyValuesTodaysHoldingsNextToTheIndex() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/history?days=1100", portfolio).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].holdings").isNumber());
        mvc.perform(get("/api/v1/portfolios/{id}/history?days=1", portfolio).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pricesLineUpEveryHoldingOnOneDateAxisNextToTheIndex() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/prices?days=1830", portfolio).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dates[0]").isString())
                .andExpect(jsonPath("$.securities[0].ticker").value("AAPL"))
                .andExpect(jsonPath("$.securities[0].quantity").value(10))
                .andExpect(jsonPath("$.securities[0].closes.length()").value(org.hamcrest.Matchers.greaterThan(1)))
                .andExpect(jsonPath("$.index[0]").value(100.0));
        mvc.perform(get("/api/v1/portfolios/{id}/prices?days=5", portfolio).with(asUser(chen, Role.CLIENT)))
                .andExpect(status().isBadRequest());
    }

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }
}

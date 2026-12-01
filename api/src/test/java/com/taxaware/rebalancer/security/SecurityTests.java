package com.taxaware.rebalancer.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.IntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Login issues a real token; the API refuses calls without one and hides other users' portfolios. */
@Transactional
class SecurityTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    long demoPortfolio;
    long otherUser;
    long otherPortfolio;
    long otherRun;

    @BeforeEach
    void setUp() {
        demoPortfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT u.id, 'Mine', b.id, 0 FROM app_user u, benchmark b WHERE u.email = 'demo@rebalancer.local'
                RETURNING id""", Long.class);
        otherUser = jdbc.queryForObject(
                "INSERT INTO app_user (email, password_hash) VALUES ('other@example.com', 'x') RETURNING id", Long.class);
        otherPortfolio = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT ?, 'Theirs', b.id, 0 FROM benchmark b RETURNING id""", Long.class, otherUser);
        otherRun = jdbc.queryForObject(
                "INSERT INTO optimization_run (portfolio_id, status, lambda_tax) VALUES (?, 'PENDING', 0.05) RETURNING id",
                Long.class, otherPortfolio);
    }

    @Test
    void apiRequiresAToken() throws Exception {
        mvc.perform(get("/api/v1/portfolios")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/portfolios").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void loginReturnsATokenThatWorks() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"demo@rebalancer.local\", \"password\": \"demo1234\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(body).get("token").asText();
        assertThat(token.split("\\.")).hasSize(3); // header.payload.signature

        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("demo@rebalancer.local"))
                .andExpect(jsonPath("$.roles[0]").value("CLIENT"));
        mvc.perform(get("/api/v1/portfolios/{id}", demoPortfolio).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    void wrongPasswordAndUnknownEmailGetTheSameAnswer() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"demo@rebalancer.local\", \"password\": \"nope\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"nobody@example.com\", \"password\": \"nope\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
    }

    @Test
    void otherUsersPortfoliosAndRunsLookMissing() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}", otherPortfolio).with(demoUser())).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/portfolios/{id}/holdings", otherPortfolio).with(demoUser()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/optimizations/{id}", otherRun).with(demoUser())).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/optimizations/{id}/approve", otherRun).with(demoUser()))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/portfolios/{id}", otherPortfolio).with(asUser(otherUser)))
                .andExpect(status().isOk());
    }

    @Test
    void portfolioListShowsOnlyYourOwn() throws Exception {
        mvc.perform(get("/api/v1/portfolios").with(asUser(otherUser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Theirs"));
    }
}

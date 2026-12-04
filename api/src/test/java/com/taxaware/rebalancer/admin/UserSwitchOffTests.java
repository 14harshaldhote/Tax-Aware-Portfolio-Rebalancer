package com.taxaware.rebalancer.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.security.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Switching a user off. Not wrapped in a test transaction: sign-in writes its audit row in a
 * transaction of its own, which would wait on the test's lock on the audit chain.
 */
class UserSwitchOffTests extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    long admin;
    long chen;

    @BeforeEach
    void setUp() {
        admin = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'admin@rebalancer.local'", Long.class);
        chen = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'chen@rebalancer.local'", Long.class);
    }

    @AfterEach
    void switchBackOn() {
        jdbc.update("UPDATE app_user SET active = TRUE WHERE id = ?", chen);
    }

    @Test
    void aSwitchedOffUserCannotSignInOrRefresh() throws Exception {
        String login = "{\"email\":\"chen@rebalancer.local\",\"password\":\"demo1234\"}";
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(login))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Robert Chen"))
                .andReturn().getResponse().getContentAsString();
        String refresh = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body).get("refreshToken").asText();

        mvc.perform(put("/api/v1/admin/users/{id}/active", chen).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(login))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(put("/api/v1/admin/users/{id}/active", chen).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}"))
                .andExpect(jsonPath("$.active").value(true));
        mvc.perform(put("/api/v1/admin/users/{id}/active", admin).with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isUnprocessableEntity());
    }

}

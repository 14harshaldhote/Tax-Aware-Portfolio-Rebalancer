package com.taxaware.rebalancer.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.taxaware.rebalancer.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read-only transactions go to the replica pool, everything else to the primary. Both pools point at
 * the same test database here; their connections carry different application names, so we can see
 * which pool answered.
 */
class ReadReplicaTests extends IntegrationTestBase {

    @DynamicPropertySource
    static void replica(DynamicPropertyRegistry registry) {
        registry.add("rebalancer.datasource.replica.url", POSTGRES_URL::get);
        registry.add("rebalancer.datasource.replica.username", () -> "test");
        registry.add("rebalancer.datasource.replica.password", () -> "test");
        registry.add("rebalancer.datasource.replica.hikari.data-source-properties.ApplicationName", () -> "replica");
        registry.add("spring.datasource.hikari.data-source-properties.ApplicationName", () -> "primary");
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager txManager;

    @Test
    void readOnlyTransactionsUseTheReplicaAndWritesThePrimary() {
        TransactionTemplate readOnly = new TransactionTemplate(txManager);
        readOnly.setReadOnly(true);
        TransactionTemplate readWrite = new TransactionTemplate(txManager);

        assertThat(readOnly.<String>execute(s -> appName())).isEqualTo("replica");
        assertThat(readWrite.<String>execute(s -> appName())).isEqualTo("primary");
        assertThat(appName()).isEqualTo("primary");   // no transaction at all: primary
    }

    private String appName() {
        return jdbc.queryForObject("SELECT current_setting('application_name')", String.class);
    }
}

package com.taxaware.rebalancer.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

/**
 * Sends read-only transactions to a Postgres read replica. Off unless
 * {@code rebalancer.datasource.replica.url} is set; with one database nothing changes.
 *
 * <p>How it routes: every service method that only reads is already
 * {@code @Transactional(readOnly = true)}. Spring marks that transaction's connection read-only
 * before running any SQL. {@link LazyConnectionDataSourceProxy} hands out a placeholder connection
 * and only fetches a real one at the first statement, from the replica pool if the connection was
 * marked read-only, otherwise from the primary. Writes, locks (SELECT ... FOR UPDATE) and Flyway
 * always use the primary.
 *
 * <p>The catch is replication lag: a replica can be a fraction of a second behind. Screens tolerate
 * that (dashboards, reports, polling a run), but anything that reads its own write and then
 * decides on it (approval, trading) runs in a read-write transaction and so on the primary.
 */
@Configuration
@ConditionalOnProperty("rebalancer.datasource.replica.url")
public class ReadReplicaConfig {

    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource primaryDataSource(ObjectProvider<JdbcConnectionDetails> details, DataSourceProperties properties) {
        JdbcConnectionDetails d = details.getIfAvailable();
        HikariDataSource ds = DataSourceBuilder.create().type(HikariDataSource.class)
                .url(d != null ? d.getJdbcUrl() : properties.determineUrl())
                .username(d != null ? d.getUsername() : properties.determineUsername())
                .password(d != null ? d.getPassword() : properties.determinePassword())
                .build();
        ds.setPoolName("primary");
        return ds;
    }

    @Bean
    @ConfigurationProperties("rebalancer.datasource.replica.hikari")
    HikariDataSource replicaDataSource(@Value("${rebalancer.datasource.replica.url}") String url,
                                       @Value("${rebalancer.datasource.replica.username:${spring.datasource.username:}}") String user,
                                       @Value("${rebalancer.datasource.replica.password:${spring.datasource.password:}}") String password) {
        HikariDataSource ds = DataSourceBuilder.create().type(HikariDataSource.class)
                .url(url).username(user).password(password).build();
        ds.setPoolName("replica");
        ds.setReadOnly(true);
        return ds;
    }

    @Bean
    @Primary
    DataSource dataSource(@Qualifier("primaryDataSource") DataSource primary,
                          @Qualifier("replicaDataSource") DataSource replica) {
        LazyConnectionDataSourceProxy routing = new LazyConnectionDataSourceProxy(primary);
        routing.setReadOnlyDataSource(replica);
        return routing;
    }
}

package com.taxaware.rebalancer.config;

import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Cluster-wide locks for scheduled jobs (ShedLock, backed by the shedlock table).
 *
 * <p>@Scheduled runs on every instance. That is right for the sweeper and the outbox relay, which
 * use SKIP LOCKED and share the work, but wrong for the nightly batch: three API instances would
 * review every portfolio three times. The batch takes a named lock first; the instances that lose
 * skip that run. Lock times use the database clock ({@code usingDbTime}), so drifting instance
 * clocks can't both think they hold it.
 *
 * <p>Used through {@link LockingTaskExecutor} rather than the @SchedulerLock annotation: no proxy
 * needed, so it behaves the same under Spring AOT, and the manual "run now" endpoint shares the lock.
 */
@Configuration
public class SchedulingConfig {

    @Bean
    LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
    }

    @Bean
    LockingTaskExecutor lockingTaskExecutor(LockProvider lockProvider) {
        return new DefaultLockingTaskExecutor(lockProvider);
    }
}

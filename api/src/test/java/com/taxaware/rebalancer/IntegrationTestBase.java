package com.taxaware.rebalancer;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.taxaware.rebalancer.security.Role;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * One real Postgres and one real Redis for all integration tests. The container is started once per JVM and the
 * Spring context is cached, so adding more test classes stays fast.
 */
// Tests call the sweeper and the outbox relay directly, and start the batch themselves.
@SpringBootTest(properties = {"rebalancer.sweeper.interval=1h", "rebalancer.outbox.interval=1h",
    "rebalancer.outbox.grace=0s", "rebalancer.batch.enabled=false", "rebalancer.batch.lock-at-least=0s"})
// Metrics and tracing on, as in production (Spring Boot switches them off in tests by default).
@AutoConfigureObservability
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    /** For tests that need a second pool on the same database (read replica routing). */
    protected static final java.util.function.Supplier<Object> POSTGRES_URL = POSTGRES::getJdbcUrl;

    /** The seeded demo client (id 1, owner of every test portfolio), as a validated JWT. */
    protected static RequestPostProcessor demoUser() {
        return asUser(1, Role.CLIENT);
    }

    protected static RequestPostProcessor asUser(long userId) {
        return asUser(userId, Role.CLIENT);
    }

    /** A JWT for this user with these roles in the "roles" claim, as the login endpoint issues it. */
    protected static RequestPostProcessor asUser(long userId, Role... roles) {
        List<String> names = Arrays.stream(roles).map(Role::name).toList();
        return jwt().jwt(j -> j.subject(String.valueOf(userId)).claim("roles", names))
                .authorities(names.stream().map(n -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + n)).toList());
    }
}

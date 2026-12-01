package com.taxaware.rebalancer;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.taxaware.rebalancer.security.Role;
import java.util.Arrays;
import java.util.List;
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
@SpringBootTest(properties = "rebalancer.sweeper.interval=1h")  // tests call the sweeper directly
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

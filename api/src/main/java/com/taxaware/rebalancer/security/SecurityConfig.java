package com.taxaware.rebalancer.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

/**
 * Stateless JWT security, with our own roles (no external identity provider).
 *
 * <p>POST /api/v1/auth/login checks the password (BCrypt) and returns a short-lived access token
 * plus a refresh token; every other API call sends the access token as "Authorization: Bearer ...".
 * The token's "roles" claim (CLIENT, ADVISOR, APPROVER, VIEWER, ADMIN) becomes ROLE_* authorities.
 * A logged-out token's id (jti) sits on a Redis deny list until it expires, and the decoder refuses it.
 *
 * <p>Tokens are HMAC-SHA256 signed with a shared secret: enough for one service. With several
 * services or an identity provider the switch is to RS256 and a JWKS URL; the rest stays the same.
 *
 * <p>CSRF protection is off because no cookie authenticates a request: a forged cross-site form
 * cannot attach the bearer header.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, IdempotencyFilter idempotency) throws Exception {
        return http
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/refresh").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        // Public keys for checking signed records: customers and auditors need no account.
                        .requestMatchers(HttpMethod.GET, "/api/v1/signing-keys").permitAll()
                        // Scraped by Prometheus inside the private network; block it at the ingress in production.
                        .requestMatchers("/actuator/prometheus").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(roles())))
                // After authentication, so the replay cache is keyed by the caller.
                .addFilterAfter(idempotency, AuthorizationFilter.class)
                .httpBasic(b -> b.disable())
                .formLogin(f -> f.disable())
                .build();
    }

    /** The token's "roles" claim becomes ROLE_CLIENT, ROLE_APPROVER, ... */
    static JwtAuthenticationConverter roles() {
        var authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    SecretKey jwtKey(@Value("${rebalancer.jwt.secret}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("rebalancer.jwt.secret must be at least 32 bytes for HS256");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtKey));
    }

    /** Signature and expiry first, then the deny list: a logged-out token is rejected like a forged one. */
    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtKey, @Lazy TokenService tokens) {
        JwtDecoder signed = NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build();
        return token -> {
            Jwt jwt = signed.decode(token);
            if (tokens.isRevoked(jwt.getId())) {
                throw new BadJwtException("Token has been revoked");
            }
            return jwt;
        };
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}

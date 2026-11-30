package com.taxaware.rebalancer.security;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth", description = "Log in for a bearer token")
public class AuthController {

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {
    }

    public record LoginResponse(String token, String tokenType, Instant expiresAt, String email, String role) {
    }

    public record Me(long userId, String email, String role) {
    }

    private record UserRow(long id, String email, String passwordHash, String role) {
    }

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final Duration ttl;

    public AuthController(JdbcTemplate jdbc, PasswordEncoder passwords, JwtEncoder encoder,
                          @Value("${rebalancer.jwt.ttl:8h}") Duration ttl) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.encoder = encoder;
        this.ttl = ttl;
    }

    @PostMapping("/login")
    @Operation(summary = "Exchange email and password for a JWT (demo: demo@rebalancer.local / demo1234)")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        UserRow user = find(request.email());
        // Same answer for "no such user" and "wrong password", so the endpoint can't be used to probe emails.
        if (user == null || !passwords.matches(request.password(), user.passwordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        Instant now = Instant.now();
        Instant expires = now.plus(ttl);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("rebalancer-api")
                .subject(String.valueOf(user.id()))
                .issuedAt(now)
                .expiresAt(expires)
                .claims(c -> c.putAll(Map.of("email", user.email(), "role", user.role())))
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        return new LoginResponse(token, "Bearer", expires, user.email(), user.role());
    }

    @GetMapping("/me")
    @Operation(summary = "Who the bearer token belongs to")
    public Me me(@AuthenticationPrincipal Jwt jwt) {
        return new Me(Long.parseLong(jwt.getSubject()), jwt.getClaimAsString("email"), jwt.getClaimAsString("role"));
    }

    private UserRow find(String email) {
        try {
            return jdbc.queryForObject("SELECT id, email, password_hash, role FROM app_user WHERE lower(email) = lower(?)",
                    (rs, i) -> new UserRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)), email);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }
}

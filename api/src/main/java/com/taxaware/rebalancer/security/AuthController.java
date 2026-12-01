package com.taxaware.rebalancer.security;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.security.TokenService.Tokens;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth", description = "Log in, refresh and log out")
public class AuthController {

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {
    }

    public record RefreshRequest(@NotBlank String refreshToken) {
    }

    public record LogoutRequest(String refreshToken) {
    }

    public record LoginResponse(String token, String tokenType, Instant expiresAt, String refreshToken,
                                Instant refreshExpiresAt, long userId, String email, String fullName,
                                List<String> roles) {
    }

    public record Me(long userId, String email, List<String> roles) {
    }

    private record UserRow(long id, String email, String passwordHash, boolean active, String fullName) {
    }

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final AuditService audit;

    public AuthController(JdbcTemplate jdbc, PasswordEncoder passwords, TokenService tokens, AuditService audit) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.tokens = tokens;
        this.audit = audit;
    }

    @PostMapping("/login")
    @Operation(summary = "Exchange email and password for an access token and a refresh token "
            + "(demo users: demo, advisor, approver, viewer, admin @rebalancer.local / demo1234)")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        UserRow user = find(request.email());
        // Same answer for "no such user" and "wrong password", so the endpoint can't be used to probe emails.
        if (user == null || !passwords.matches(request.password(), user.passwordHash())) {
            audit.recordAs(user == null ? null : user.id(), request.email(), "LOGIN_FAILED", Map.of());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }
        if (!user.active()) {
            audit.recordAs(user.id(), user.email(), "LOGIN_DISABLED", Map.of());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account is switched off; ask an administrator");
        }
        Tokens t = tokens.issue(user.id());
        jdbc.update("UPDATE app_user SET last_login_at = now() WHERE id = ?", user.id());
        audit.recordAs(user.id(), user.email(), "LOGIN", Map.of("roles", t.roles()));
        return response(user.id(), user.email(), user.fullName(), t);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Swap a refresh token for a new access token and a new refresh token (the old one stops working)")
    public LoginResponse refresh(@Valid @RequestBody RefreshRequest request) {
        Tokens t = tokens.refresh(request.refreshToken());
        long userId = Long.parseLong(JwtSubject.of(t.accessToken()));
        var row = jdbc.queryForMap("SELECT email, full_name FROM app_user WHERE id = ?", userId);
        return response(userId, (String) row.get("email"), (String) row.get("full_name"), t);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Revoke this login's refresh tokens and the current access token")
    public void logout(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) LogoutRequest request) {
        tokens.logout(request == null ? null : request.refreshToken(), jwt.getId(), jwt.getExpiresAt());
        audit.recordAs(Long.parseLong(jwt.getSubject()), jwt.getClaimAsString("email"), "LOGOUT", Map.of());
    }

    @GetMapping("/me")
    @Operation(summary = "Who the bearer token belongs to")
    public Me me(@AuthenticationPrincipal Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        return new Me(Long.parseLong(jwt.getSubject()), jwt.getClaimAsString("email"), roles == null ? List.of() : roles);
    }

    private static LoginResponse response(long userId, String email, String fullName, Tokens t) {
        return new LoginResponse(t.accessToken(), "Bearer", t.accessExpiresAt(), t.refreshToken(), t.refreshExpiresAt(),
                userId, email, fullName, t.roles());
    }

    private UserRow find(String email) {
        try {
            return jdbc.queryForObject("SELECT id, email, password_hash, active, full_name FROM app_user WHERE lower(email) = lower(?)",
                    (rs, i) -> new UserRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                            rs.getString(5)), email);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    /** Reads "sub" from a token this service just signed (no need to verify our own signature). */
    private static final class JwtSubject {
        static String of(String token) {
            try {
                return com.nimbusds.jwt.SignedJWT.parse(token).getJWTClaimsSet().getSubject();
            } catch (java.text.ParseException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}

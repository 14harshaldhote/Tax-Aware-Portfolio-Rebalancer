package com.taxaware.rebalancer.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues and revokes tokens.
 *
 * <ul>
 *   <li><b>Access token</b>: a JWT, valid {@code access-ttl} (15 min). Carries the user id, email,
 *       roles and a unique id (jti). Checked by signature alone, so no database hit per request.</li>
 *   <li><b>Refresh token</b>: 32 random bytes, valid {@code refresh-ttl} (7 days), stored only as a
 *       SHA-256 hash. Exchanging it rotates it (old one revoked, new one issued). Presenting an
 *       already-rotated token means a copy leaked, so the whole family is revoked.</li>
 *   <li><b>Logout</b>: revokes the refresh family and puts the access token's jti on a Redis deny
 *       list until it would have expired anyway, so a stolen access token dies at once.</li>
 * </ul>
 */
@Service
public class TokenService {

    public record Tokens(String accessToken, Instant accessExpiresAt, String refreshToken, Instant refreshExpiresAt,
                         List<String> roles) {
    }

    record UserRow(long id, String email, List<String> roles) {
    }

    private static final String DENY_PREFIX = "rebalancer:revoked-jti:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final JwtEncoder encoder;
    private final StringRedisTemplate redis;
    private final Duration accessTtl;
    private final Duration refreshTtl;

    public TokenService(JdbcTemplate jdbc, JwtEncoder encoder, StringRedisTemplate redis,
                        @Value("${rebalancer.jwt.access-ttl:15m}") Duration accessTtl,
                        @Value("${rebalancer.jwt.refresh-ttl:7d}") Duration refreshTtl) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.redis = redis;
        this.accessTtl = accessTtl;
        this.refreshTtl = refreshTtl;
    }

    @Transactional
    public Tokens issue(long userId) {
        return issue(load(userId), UUID.randomUUID());
    }

    /** Rotate a refresh token. Throws {@link InvalidTokenException} if it is unknown, expired or reused. */
    @Transactional(noRollbackFor = InvalidTokenException.class)
    public Tokens refresh(String refreshToken) {
        var rows = jdbc.queryForList("""
                SELECT id, user_id, family_id, expires_at < now() AS expired, revoked_at IS NOT NULL AS revoked
                FROM refresh_token WHERE token_hash = ? FOR UPDATE
                """, sha256(refreshToken));
        if (rows.isEmpty()) {
            throw new InvalidTokenException("Unknown refresh token");
        }
        var row = rows.getFirst();
        UUID family = (UUID) row.get("family_id");
        if ((Boolean) row.get("revoked")) {
            // Reuse of a rotated token: someone else has a copy. Kill every token in the family.
            jdbc.update("UPDATE refresh_token SET revoked_at = now() WHERE family_id = ? AND revoked_at IS NULL", family);
            throw new InvalidTokenException("Refresh token reuse detected; all sessions from this login were signed out");
        }
        if ((Boolean) row.get("expired")) {
            throw new InvalidTokenException("Refresh token expired");
        }
        Tokens next = issue(load(((Number) row.get("user_id")).longValue()), family);
        jdbc.update("UPDATE refresh_token SET revoked_at = now(), "
                + "replaced_by = (SELECT id FROM refresh_token WHERE token_hash = ?) WHERE id = ?",
                sha256(next.refreshToken()), row.get("id"));
        return next;
    }

    /** Revoke the refresh family (if given) and deny-list the access token until it expires. */
    @Transactional
    public void logout(String refreshToken, String accessJti, Instant accessExpiresAt) {
        if (refreshToken != null && !refreshToken.isBlank()) {
            jdbc.update("""
                    UPDATE refresh_token SET revoked_at = now()
                    WHERE family_id = (SELECT family_id FROM refresh_token WHERE token_hash = ?) AND revoked_at IS NULL
                    """, sha256(refreshToken));
        }
        if (accessJti != null && accessExpiresAt != null) {
            Duration left = Duration.between(Instant.now(), accessExpiresAt);
            if (!left.isNegative() && !left.isZero()) {
                redis.opsForValue().set(DENY_PREFIX + accessJti, "1", left);
            }
        }
    }

    public boolean isRevoked(String jti) {
        return jti != null && Boolean.TRUE.equals(redis.hasKey(DENY_PREFIX + jti));
    }

    private Tokens issue(UserRow user, UUID family) {
        Instant now = Instant.now();
        Instant accessExpires = now.plus(accessTtl);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("rebalancer-api")
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(user.id()))
                .issuedAt(now)
                .expiresAt(accessExpires)
                .claims(c -> c.putAll(Map.of("email", user.email(), "roles", user.roles())))
                .build();
        String access = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant refreshExpires = now.plus(refreshTtl);
        jdbc.update("INSERT INTO refresh_token (user_id, family_id, token_hash, expires_at) VALUES (?, ?, ?, ?)",
                user.id(), family, sha256(refresh), java.sql.Timestamp.from(refreshExpires));
        return new Tokens(access, accessExpires, refresh, refreshExpires, user.roles());
    }

    UserRow load(long userId) {
        var user = jdbc.queryForMap("SELECT email, active FROM app_user WHERE id = ?", userId);
        if (!Boolean.TRUE.equals(user.get("active"))) {
            throw new InvalidTokenException("This account is switched off");
        }
        String email = (String) user.get("email");
        List<String> roles = jdbc.queryForList("SELECT role FROM user_role WHERE user_id = ? ORDER BY role", String.class,
                userId);
        return new UserRow(userId, email, roles);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static class InvalidTokenException extends RuntimeException {
        public InvalidTokenException(String message) {
            super(message);
        }
    }
}

package com.taxaware.rebalancer.admin;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.security.CurrentUser;
import com.taxaware.rebalancer.security.Role;
import com.taxaware.rebalancer.security.Role.Permission;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * User administration: who can sign in and with which roles. Every change is audited, and the
 * user's refresh tokens are revoked so the new roles apply at their next sign-in or token refresh
 * (an access token already issued keeps its roles until it expires, a few minutes at most).
 */
@Service
public class AdminService {

    public record AdminUser(long id, String email, String fullName, List<String> roles, boolean active,
                            Instant lastLoginAt, Instant createdAt, int portfolios, String household) {
    }

    public record RoleInfo(String role, List<String> permissions, String description, int users) {
    }

    private static final Map<Role, String> DESCRIPTIONS = Map.of(
            Role.CLIENT, "Owns portfolios. Views them, proposes rebalances and trades by hand.",
            Role.ADVISOR, "Manages every client's portfolios. Proposes and trades for them.",
            Role.APPROVER, "The checker. Approves or rejects proposals made by someone else.",
            Role.VIEWER, "Read only, on every portfolio. For auditors and relationship managers.",
            Role.ADMIN, "Everything, plus user administration and audit-chain checks.");

    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public AdminService(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<AdminUser> users() {
        return jdbc.query("""
                SELECT u.id, u.email, u.full_name, u.active, u.last_login_at, u.created_at,
                       coalesce(string_agg(DISTINCT r.role, ',' ORDER BY r.role), '') AS roles,
                       (SELECT count(*) FROM portfolio p WHERE p.owner_id = u.id) AS portfolios,
                       (SELECT h.name FROM household_owner ho JOIN household h ON h.id = ho.household_id
                        WHERE ho.user_id = u.id) AS household
                FROM app_user u LEFT JOIN user_role r ON r.user_id = u.id
                GROUP BY u.id ORDER BY u.id
                """, (rs, i) -> new AdminUser(rs.getLong("id"), rs.getString("email"), rs.getString("full_name"),
                split(rs.getString("roles")), rs.getBoolean("active"), instant(rs.getTimestamp("last_login_at")),
                instant(rs.getTimestamp("created_at")), rs.getInt("portfolios"), rs.getString("household")));
    }

    @Transactional(readOnly = true)
    public List<RoleInfo> roles() {
        Map<String, Integer> counts = new java.util.HashMap<>();
        jdbc.query("SELECT role, count(*) FROM user_role r JOIN app_user u ON u.id = r.user_id WHERE u.active GROUP BY role",
                rs -> {
                    counts.put(rs.getString(1), rs.getInt(2));
                });
        return Arrays.stream(Role.values())
                .map(r -> new RoleInfo(r.name(), r.permissions().stream().map(Permission::name).toList(),
                        DESCRIPTIONS.get(r), counts.getOrDefault(r.name(), 0)))
                .toList();
    }

    @Transactional
    public AdminUser setRoles(long userId, Set<Role> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new BusinessRuleException("A user needs at least one role; switch the user off instead");
        }
        List<String> before = currentRoles(userId);
        CurrentUser me = CurrentUser.get();
        if (me.id() == userId && before.contains(Role.ADMIN.name()) && !roles.contains(Role.ADMIN)) {
            throw new BusinessRuleException("You can't remove your own admin role; ask another admin");
        }
        List<String> after = EnumSet.copyOf(roles).stream().map(Role::name).toList();
        jdbc.update("DELETE FROM user_role WHERE user_id = ?", userId);
        for (String role : after) {
            jdbc.update("INSERT INTO user_role (user_id, role) VALUES (?, ?)", userId, role);
        }
        revokeSessions(userId);
        audit.record("ROLES_CHANGED", "user", userId, null, Map.of("before", before, "after", after));
        return user(userId);
    }

    @Transactional
    public AdminUser setActive(long userId, boolean active) {
        currentRoles(userId);
        if (!active && CurrentUser.get().id() == userId) {
            throw new BusinessRuleException("You can't switch off your own account");
        }
        jdbc.update("UPDATE app_user SET active = ? WHERE id = ?", active, userId);
        if (!active) {
            revokeSessions(userId);
        }
        audit.record(active ? "USER_ENABLED" : "USER_DISABLED", "user", userId, null, Map.of());
        return user(userId);
    }

    private AdminUser user(long userId) {
        return users().stream().filter(u -> u.id() == userId).findFirst()
                .orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
    }

    /** The user's roles now; throws if there is no such user. */
    private List<String> currentRoles(long userId) {
        Integer exists = jdbc.queryForObject("SELECT count(*) FROM app_user WHERE id = ?", Integer.class, userId);
        if (exists == null || exists == 0) {
            throw new NotFoundException("User " + userId + " not found");
        }
        return jdbc.queryForList("SELECT role FROM user_role WHERE user_id = ? ORDER BY role", String.class, userId);
    }

    private void revokeSessions(long userId) {
        jdbc.update("UPDATE refresh_token SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL", userId);
    }

    private static List<String> split(String csv) {
        return csv == null || csv.isEmpty() ? List.of() : List.of(csv.split(","));
    }

    private static Instant instant(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}

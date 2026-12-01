package com.taxaware.rebalancer.security;

import com.taxaware.rebalancer.security.Role.Permission;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/** The caller, read from the validated JWT: user id from "sub", roles from the "roles" claim. */
public record CurrentUser(long id, String email, Set<Role> roles) {

    public static CurrentUser get() {
        return find().orElseThrow(() -> new IllegalStateException("No authenticated user"));
    }

    /** Empty outside a request (e.g. a scheduled job). */
    public static Optional<CurrentUser> find() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof Jwt jwt)) {
            return Optional.empty();
        }
        Set<Role> roles = EnumSet.noneOf(Role.class);
        for (GrantedAuthority a : auth.getAuthorities()) {
            String name = a.getAuthority();
            if (name.startsWith("ROLE_")) {
                try {
                    roles.add(Role.valueOf(name.substring(5)));
                } catch (IllegalArgumentException ignored) {
                    // unknown role in a token: grants nothing
                }
            }
        }
        return Optional.of(new CurrentUser(Long.parseLong(jwt.getSubject()), jwt.getClaimAsString("email"), roles));
    }

    public boolean admin() {
        return roles.contains(Role.ADMIN);
    }

    public boolean can(Permission permission) {
        return roles.stream().anyMatch(r -> r.permissions().contains(permission));
    }
}

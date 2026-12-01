package com.taxaware.rebalancer.security;

import java.util.EnumSet;
import java.util.Set;

/**
 * Roles travel in the JWT "roles" claim, so every request carries them and no lookup is needed.
 * What each role may do on a portfolio it is a member of:
 */
public enum Role {
    CLIENT(Permission.VIEW, Permission.TRADE),
    ADVISOR(Permission.VIEW, Permission.TRADE),
    APPROVER(Permission.VIEW, Permission.APPROVE),
    VIEWER(Permission.VIEW),
    ADMIN(Permission.VIEW, Permission.TRADE, Permission.APPROVE, Permission.ADMINISTER);

    private final Set<Permission> permissions;

    Role(Permission first, Permission... rest) {
        this.permissions = EnumSet.of(first, rest);
    }

    public Set<Permission> permissions() {
        return permissions;
    }

    /** VIEW: read. TRADE: propose and trade manually. APPROVE: decide others' proposals. ADMINISTER: audit checks. */
    public enum Permission { VIEW, TRADE, APPROVE, ADMINISTER }
}

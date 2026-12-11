package com.rollingstone.policy;

import java.util.List;

/**
 * A user's complete scope state, as the access context publishes it (full state, ADR-0006 §3).
 *
 * @param subject the user's subject in the tenant's realm
 * @param status active or disabled
 * @param grants every scope grant; empty means no access to scoped resources
 * @param version the aggregate version
 *
 * <p>Implements: ADR-0006 §3; WMS §17 revision R6.
 */
public record UserScopes(String subject, Status status, List<ScopeGrant> grants, long version) {

    public enum Status {
        ACTIVE, DISABLED
    }

    public UserScopes {
        grants = List.copyOf(grants);
    }

    public boolean disabled() {
        return status == Status.DISABLED;
    }
}

package com.rollingstone.access.domain;

import java.util.List;

import com.rollingstone.policy.ScopeGrant;
import com.rollingstone.policy.UserScopes;

/**
 * A user's scope assignments and status in one tenant: the {@code User} aggregate of the access context. A user with no
 * record yet is active with no scopes at version 0 (deny by default; ADR-0006 §4).
 *
 * <p>Implements: ADR-0006 §3, §4; WMS §19 "Concurrency".
 */
public record UserAccess(String subject, UserScopes.Status status, List<ScopeGrant> grants, long version) {

    public UserAccess {
        grants = List.copyOf(grants);
    }

    public static UserAccess none(String subject) {
        return new UserAccess(subject, UserScopes.Status.ACTIVE, List.of(), 0);
    }

    /** The strong ETag for If-Match (WMS §19). */
    public String etag() {
        return "\"v" + version + "\"";
    }

    public boolean disabled() {
        return status == UserScopes.Status.DISABLED;
    }

    public UserScopes scopes() {
        return new UserScopes(subject, status, grants, version);
    }
}

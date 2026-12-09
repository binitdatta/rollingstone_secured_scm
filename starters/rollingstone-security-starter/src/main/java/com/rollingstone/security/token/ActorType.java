package com.rollingstone.security.token;

import java.util.Arrays;
import java.util.Optional;

/**
 * The kind of principal behind a token, from the {@code actor_type} claim set by the realm template.
 *
 * <p>Implements: FEDRAMP §10 "Event schema" (actor type), §18 "Agent identity"; docs/plan/PHASE-2-FOUNDATION.md §3.4.
 */
public enum ActorType {
    HUMAN("human"),
    SERVICE("service"),
    AI("ai");

    private final String claimValue;

    ActorType(String claimValue) {
        this.claimValue = claimValue;
    }

    public String claimValue() {
        return claimValue;
    }

    public static Optional<ActorType> fromClaim(Object value) {
        return Arrays.stream(values()).filter(type -> type.claimValue.equals(value)).findFirst();
    }
}

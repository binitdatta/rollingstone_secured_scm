package com.rollingstone.security.token;

/**
 * Claim names Rollingstone relies on. Values are set by the realm template mappers (docs/plan/PHASE-2-FOUNDATION.md §3.4).
 *
 * <p>Implements: DEV-03; FEDRAMP §10.
 */
public final class RollingstoneClaims {

    public static final String TENANT = "tenant";
    public static final String ACTOR_TYPE = "actor_type";
    public static final String AUTHORIZED_PARTY = "azp";
    public static final String REALM_ACCESS = "realm_access";
    public static final String ROLES = "roles";
    public static final String SCOPE = "scope";
    public static final String TOKEN_TYPE = "typ";
    public static final String CONFIRMATION = "cnf";
    public static final String JWK_THUMBPRINT = "jkt";
    public static final String AUTH_METHOD_REFERENCES = "amr";

    private RollingstoneClaims() {
    }
}

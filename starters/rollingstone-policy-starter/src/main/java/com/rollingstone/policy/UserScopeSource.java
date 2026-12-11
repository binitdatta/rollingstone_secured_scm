package com.rollingstone.policy;

import java.util.Optional;

import com.rollingstone.tenant.TenantKey;

/**
 * Where the evaluator reads a user's scopes. In every checking service it is the service's own projection
 * ({@code user_scope_projection}), fed by the access context's events (ADR-0006 §3). The access service, which owns the
 * assignments, supplies its authoritative tables instead.
 *
 * <p>Implements: ADR-0006 §3; WMS §03 (reads through projections the consumer owns).
 */
public interface UserScopeSource {

    /** The user's scopes in the tenant, or empty if the user has no scope record (deny by default). */
    Optional<UserScopes> find(TenantKey tenant, String subject);
}

package com.rollingstone.policy;

import java.util.Optional;

import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.security.web.PrincipalGate;
import com.rollingstone.tenant.TenantKey;

/**
 * Refuses a disabled user on the next request, even while their access token is still valid (ADR-0006 §3; WMS §15
 * "Lifecycle"). Keycloak also ends their sessions, so no new token is issued. Workloads acting for themselves and
 * tenant-less platform callers are not users of the access context and are not checked here.
 *
 * <p>Implements: ADR-0006 §3; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC6; WMS §15 "Lifecycle"; FEDRAMP §4.
 */
public class DisabledUserGate implements PrincipalGate {

    private final UserScopeSource scopes;

    public DisabledUserGate(UserScopeSource scopes) {
        this.scopes = scopes;
    }

    @Override
    public Optional<String> refuse(RollingstonePrincipal principal) {
        if (principal.tenantKey() == null || principal.actorType() == ActorType.SERVICE) {
            return Optional.empty();
        }
        return scopes.find(TenantKey.of(principal.tenantKey()), principal.subject())
                .filter(UserScopes::disabled)
                .map(user -> PolicyDecision.USER_DISABLED);
    }
}

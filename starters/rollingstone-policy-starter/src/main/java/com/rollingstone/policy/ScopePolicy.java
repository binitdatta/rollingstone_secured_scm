package com.rollingstone.policy;

import java.util.Optional;

import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;

/**
 * The ADR-0006 §4 rules:
 * <ul>
 * <li>no tenant (platform callers): denied;</li>
 * <li>a workload acting for itself: limited by its client's OAuth scopes and audience, which the endpoint's
 * {@code @PreAuthorize} checks; never given a facility scope, never an implicit {@code ALL};</li>
 * <li>a person or an AI actor: denied without a scope record, denied when disabled, otherwise allowed only where one of
 * their grants covers the resource. Roles never imply a scope.</li>
 * </ul>
 *
 * <p>Implements: ADR-0006 §4; WMS §15 "Scope model", "Policy checks"; FEDRAMP §11 "Policy dimensions"; G8.
 */
public class ScopePolicy implements RollingstonePolicy {

    private final UserScopeSource scopes;

    public ScopePolicy(UserScopeSource scopes) {
        this.scopes = scopes;
    }

    @Override
    public PolicyDecision decide(PolicyRequest request) {
        RollingstonePrincipal principal = request.principal();
        if (principal.tenantKey() == null) {
            return PolicyDecision.deny(PolicyDecision.NO_TENANT);
        }
        if (principal.actorType() == ActorType.SERVICE) {
            return PolicyDecision.allow(PolicyDecision.WORKLOAD);
        }
        Optional<UserScopes> user = scopes.find(TenantKey.of(principal.tenantKey()), principal.subject());
        if (user.isEmpty()) {
            return PolicyDecision.deny(PolicyDecision.NO_SCOPE);
        }
        if (user.get().disabled()) {
            return PolicyDecision.deny(PolicyDecision.USER_DISABLED);
        }
        return user.get().grants().stream().anyMatch(grant -> grant.covers(request.resource()))
                ? PolicyDecision.allow(PolicyDecision.IN_SCOPE)
                : PolicyDecision.deny(PolicyDecision.OUT_OF_SCOPE);
    }
}

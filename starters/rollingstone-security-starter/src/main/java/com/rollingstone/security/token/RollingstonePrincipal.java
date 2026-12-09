package com.rollingstone.security.token;

import java.security.Principal;
import java.util.Set;

/**
 * The validated caller. The tenant key is the realm of the validated issuer and nothing else (DEV-03; FEDRAMP §8).
 *
 * <p>Implements: DEV-03; FEDRAMP §5 "Token validation", §8 "Identity and routing", §10 "Event schema";
 * docs/plan/PHASE-2-FOUNDATION.md §2.1.
 *
 * @param subject the token subject
 * @param tenantKey the tenant, derived from the trusted issuer
 * @param clientId the authorized party ({@code azp})
 * @param actorType human, service or ai
 * @param roles realm roles
 * @param scopes OAuth scopes
 * @param authMethod how the token was presented and, when present, the authentication method references
 * @param deviceKeyThumbprint the DPoP key thumbprint ({@code cnf.jkt}) for sender-constrained tokens, else {@code null}
 */
public record RollingstonePrincipal(String subject, String tenantKey, String clientId, ActorType actorType,
        Set<String> roles, Set<String> scopes, String authMethod, String deviceKeyThumbprint) implements Principal {

    public RollingstonePrincipal {
        roles = Set.copyOf(roles);
        scopes = Set.copyOf(scopes);
    }

    @Override
    public String getName() {
        return subject;
    }
}

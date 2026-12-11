package com.rollingstone.access.persistence;

import java.util.Optional;

import org.springframework.stereotype.Component;

import com.rollingstone.access.domain.UserAccess;
import com.rollingstone.policy.UserScopeSource;
import com.rollingstone.policy.UserScopes;
import com.rollingstone.tenant.TenantKey;

/**
 * The policy starter reads scopes here, in the service that owns them, instead of from a projection of its own events
 * (ADR-0006 §3). So a disabled administrator is refused by this service at once, with no event lag.
 *
 * <p>Implements: ADR-0006 §3.
 */
@Component
public class AuthoritativeScopes implements UserScopeSource {

    private final AccessStore store;

    public AuthoritativeScopes(AccessStore store) {
        this.store = store;
    }

    @Override
    public Optional<UserScopes> find(TenantKey tenant, String subject) {
        return store.record(tenant, subject).map(UserAccess::scopes);
    }
}

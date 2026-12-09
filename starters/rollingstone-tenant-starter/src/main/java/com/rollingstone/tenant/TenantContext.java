package com.rollingstone.tenant;

import java.util.Optional;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.rollingstone.security.token.RollingstoneAuthenticationToken;

/**
 * The caller's tenant. It comes <strong>only</strong> from the validated {@link RollingstoneAuthenticationToken}
 * (the realm of the trusted issuer, DEV-03), never from {@code X-Tenant-ID}, path or query parameters or request bodies
 * (FEDRAMP §8). There is deliberately no setter: business code cannot choose or override the tenant.
 *
 * <p>Implements: DEV-02, DEV-03; FEDRAMP §8 "Identity and routing"; docs/plan/PHASE-2-FOUNDATION.md §2.2.
 */
public final class TenantContext {

    private TenantContext() {
    }

    public static Optional<TenantKey> current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof RollingstoneAuthenticationToken token && token.isAuthenticated()) {
            String tenant = token.rollingstonePrincipal().tenantKey();
            return tenant == null ? Optional.empty() : Optional.of(TenantKey.of(tenant));
        }
        return Optional.empty();
    }

    /** @throws MissingTenantContextException when there is no validated tenant (fail closed) */
    public static TenantKey require() {
        return current().orElseThrow(MissingTenantContextException::new);
    }
}

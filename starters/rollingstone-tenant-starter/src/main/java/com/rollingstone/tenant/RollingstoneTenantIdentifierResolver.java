package com.rollingstone.tenant;

import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;

/**
 * Supplies Hibernate's current tenant from {@link TenantContext}. There is no root tenant: {@link #isRoot} is always
 * false, so the filter can never be bypassed.
 *
 * <p>Once the application context has started, a session without a validated tenant cannot be opened (fail closed).
 * While the context is still starting, Spring Data validates {@code @Query} JPQL by opening a session; only then is a
 * sentinel tenant returned. It is not a valid {@link TenantKey}, so it matches no tenant's rows.
 *
 * <p>Implements: DEV-02 control 1; docs/plan/PHASE-2-FOUNDATION.md §2.2.
 */
public class RollingstoneTenantIdentifierResolver implements CurrentTenantIdentifierResolver<String>,
        ApplicationListener<ContextRefreshedEvent> {

    /** Matches no tenant: tenant keys are lower-case alphanumerics and hyphens only. */
    static final String BOOTSTRAP_SENTINEL = "__bootstrap_no_tenant__";

    private volatile boolean started;

    /** A resolver that is already in the started (strict) state, for use outside a Spring context. */
    public static RollingstoneTenantIdentifierResolver strict() {
        RollingstoneTenantIdentifierResolver resolver = new RollingstoneTenantIdentifierResolver();
        resolver.started = true;
        return resolver;
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        started = true;
    }

    @Override
    public String resolveCurrentTenantIdentifier() {
        if (!started) {
            return TenantContext.current().map(TenantKey::value).orElse(BOOTSTRAP_SENTINEL);
        }
        return TenantContext.require().value();
    }

    @Override
    public boolean validateExistingCurrentSessions() {
        return true;
    }

    @Override
    public boolean isRoot(String tenantId) {
        return false;
    }
}

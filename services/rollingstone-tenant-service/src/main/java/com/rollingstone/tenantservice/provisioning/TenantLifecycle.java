package com.rollingstone.tenantservice.provisioning;

import java.time.Clock;

import org.springframework.stereotype.Service;

import com.rollingstone.audit.Audited;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.messaging.tenant.TenantStreamRegistry;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenantservice.domain.Tenant;
import com.rollingstone.tenantservice.domain.TenantProblems;
import com.rollingstone.tenantservice.domain.TenantStatus;
import com.rollingstone.tenantservice.persistence.TenantStore;

/**
 * Tenant state changes after provisioning. Suspension publishes {@code TenantSuspended} in the same transaction, and
 * every service stops trusting the tenant's issuer within the event lag (Phase 3a §2.2).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; WMS §14, §17, §19 "Concurrency"; FEDRAMP §10; DEV-03.
 */
@Service
public class TenantLifecycle {

    private final TenantStore tenants;
    private final DomainEvents events;
    private final Clock clock;

    public TenantLifecycle(TenantStore tenants, DomainEvents events, Clock clock) {
        this.tenants = tenants;
        this.events = events;
        this.clock = clock;
    }

    /** Suspends an active tenant at the version in {@code ifMatch}; suspending a suspended tenant changes nothing. */
    @Audited(action = "tenant.suspend", resource = "tenant", resourceId = "#tenant.value()")
    public Tenant suspend(TenantKey tenant, String ifMatch) {
        Tenant current = tenants.find(tenant).orElseThrow(TenantProblems::notFound);
        if (current.status() == TenantStatus.SUSPENDED) {
            return current;
        }
        if (current.status() != TenantStatus.ACTIVE) {
            throw TenantProblems.notActive();
        }
        if (ifMatch == null || ifMatch.isBlank()) {
            throw TenantProblems.preconditionRequired();
        }
        if (!current.etag().equals(ifMatch)) {
            throw TenantProblems.preconditionFailed();
        }
        if (!tenants.transition(tenant, current.version(), TenantStatus.ACTIVE, TenantStatus.SUSPENDED, clock.instant())) {
            throw TenantProblems.preconditionFailed();
        }
        Tenant suspended = tenants.find(tenant).orElseThrow();
        events.append(tenant, TenantStreamRegistry.TENANT_SUSPENDED, null, TenantStreamRegistry.AGGREGATE_TYPE,
                tenant.value(), suspended.version(), null, TenantProvisioner.payload(suspended, TenantStatus.SUSPENDED));
        return suspended;
    }
}

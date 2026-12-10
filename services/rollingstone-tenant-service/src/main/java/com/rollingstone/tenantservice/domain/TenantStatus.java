package com.rollingstone.tenantservice.domain;

/**
 * A tenant's lifecycle. Its issuer is trusted exactly while it is {@link #ACTIVE} (DEV-03).
 *
 * <p>Implements: WMS §14 "Provisioning"; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1.
 */
public enum TenantStatus {
    /** Key reserved; the realm is being created. Not trusted. */
    PROVISIONING,
    /** TenantActivated published: trusted by every service. */
    ACTIVE,
    /** TenantSuspended published: tokens refused within the event lag. */
    SUSPENDED,
    /** Provisioning failed before activation and its realm was removed; a new request starts a new attempt. */
    FAILED
}

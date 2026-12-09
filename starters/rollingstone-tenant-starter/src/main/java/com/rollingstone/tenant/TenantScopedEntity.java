package com.rollingstone.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;

import org.hibernate.annotations.TenantId;

/**
 * Superclass of every tenant-owned entity. {@code tenant_id} is Hibernate's {@link TenantId} discriminator: Hibernate
 * sets it from {@link TenantContext} on insert and adds the tenant predicate to every query. There is no setter, so
 * business code cannot override it.
 *
 * <p>Implements: DEV-02 control 1; WMS §18 (tenant-aware keys); docs/plan/PHASE-2-FOUNDATION.md §2.2.
 */
@MappedSuperclass
public abstract class TenantScopedEntity {

    @TenantId
    @Column(name = "tenant_id", nullable = false, updatable = false, length = 64)
    private String tenantId;

    public String getTenantId() {
        return tenantId;
    }
}

package com.rollingstone.tenant;

import java.util.Collection;
import java.util.Optional;

/**
 * Resource-level tenant check, the backstop for the Hibernate filter (DEV-02 control 2). Use it before returning or
 * changing any tenant-owned resource: explicitly before mutations, and as {@code @PostAuthorize("@tenantGuard.owns(returnObject)")}
 * on reads. A mismatch throws {@link TenantResourceNotFoundException} (404), never 403 (ADR-0002).
 *
 * <p>Implements: DEV-02 control 2; FEDRAMP §5 "Authorization", §8.
 */
public class TenantGuard {

    /** Returns the entity if it belongs to the caller's tenant; otherwise 404. */
    public <T extends TenantScopedEntity> T check(T entity) {
        if (entity == null || !TenantContext.require().value().equals(entity.getTenantId())) {
            throw new TenantResourceNotFoundException();
        }
        return entity;
    }

    /** For {@code @PostAuthorize}: true when every tenant-owned value belongs to the caller; otherwise 404. */
    public boolean owns(Object value) {
        String tenant = TenantContext.require().value();
        if (value instanceof Optional<?> optional) {
            return optional.map(this::owns).orElse(true);
        }
        if (value instanceof Collection<?> collection) {
            collection.forEach(this::owns);
            return true;
        }
        String owner = value instanceof TenantScopedEntity entity ? entity.getTenantId()
                : value instanceof TenantOwned owned ? owned.tenantId() : null;
        if (owner == null) {
            throw new IllegalStateException("@tenantGuard.owns applied to a value without a tenant: "
                    + (value == null ? "null" : value.getClass().getName()));
        }
        if (!tenant.equals(owner)) {
            throw new TenantResourceNotFoundException();
        }
        return true;
    }
}

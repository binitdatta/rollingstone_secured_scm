package com.rollingstone.tenant;

/**
 * A value (entity or view) that carries the tenant it belongs to, so {@link TenantGuard} can check it.
 *
 * <p>Implements: DEV-02 control 2.
 */
public interface TenantOwned {

    String tenantId();
}

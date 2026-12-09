package com.rollingstone.tenant;

/**
 * The tenant scope of an infrastructure row (outbox, audit outbox) for code on paths the Hibernate filter does not
 * cover. Either one tenant, or the partition of events that have no tenant because the caller never authenticated
 * (for example a 401 audit event). There is no "all tenants" value: cross-tenant work runs once per partition (DEV-12).
 *
 * <p>Implements: DEV-02 control 3; DEV-12 ("jobs that span tenants run once per tenant").
 */
public sealed interface TenantPartition permits TenantPartition.Tenant, TenantPartition.Unauthenticated {

    static TenantPartition of(TenantKey tenant) {
        return new Tenant(tenant);
    }

    static TenantPartition unauthenticated() {
        return Unauthenticated.INSTANCE;
    }

    /** @return the tenant key, or {@code null} for the unauthenticated partition */
    String tenantIdOrNull();

    record Tenant(TenantKey key) implements TenantPartition {

        @Override
        public String tenantIdOrNull() {
            return key.value();
        }
    }

    enum Unauthenticated implements TenantPartition {
        INSTANCE;

        @Override
        public String tenantIdOrNull() {
            return null;
        }
    }
}

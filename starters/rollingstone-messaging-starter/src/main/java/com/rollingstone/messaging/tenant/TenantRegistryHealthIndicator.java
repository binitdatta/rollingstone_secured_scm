package com.rollingstone.messaging.tenant;

import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * DOWN until the tenant stream has been read to the offset it had at startup, and whenever the stream consumer is not
 * running: until then this service trusts no tenant, or only a stale set (DEV-03).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2; DEV-03.
 */
public class TenantRegistryHealthIndicator extends AbstractHealthIndicator {

    private final TenantStreamRegistry registry;

    public TenantRegistryHealthIndicator(TenantStreamRegistry registry) {
        this.registry = registry;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        boolean healthy = registry.isCaughtUp() && registry.isConsuming();
        (healthy ? builder.up() : builder.down())
                .withDetail("caughtUp", registry.isCaughtUp())
                .withDetail("consuming", registry.isConsuming())
                .withDetail("trustedTenants", registry.all().size());
        registry.lastChange().ifPresent(change -> builder.withDetail("lastChange", change.toString()));
    }
}

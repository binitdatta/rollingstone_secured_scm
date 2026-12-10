package com.rollingstone.tenantservice.domain;

import java.time.Instant;

/**
 * A tenant as stored by the tenant service (MAP row 1).
 *
 * <p>Implements: WMS §02 "Control plane", §14; DEV-03.
 */
public record Tenant(String tenantKey, String displayName, TenantStatus status, String tier, String cell, String realm,
        String issuer, String requestHash, long version, Instant createdAt, Instant activatedAt, Instant suspendedAt) {

    public static final String STANDARD = "STANDARD";

    /** The ETag of the tenant's current version (WMS §19 "Concurrency"). */
    public String etag() {
        return "\"v" + version + "\"";
    }
}

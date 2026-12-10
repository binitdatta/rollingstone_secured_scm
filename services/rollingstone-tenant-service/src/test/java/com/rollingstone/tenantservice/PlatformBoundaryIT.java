package com.rollingstone.tenantservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * DEV-12 point 2 at the tenant service (Phase 3a AC3): platform endpoints accept only platform tokens with the
 * platform-operator role, and the tenant endpoint only tenant tokens. Also the request checks on the platform API.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC3; DEV-03, DEV-12; FEDRAMP §5 "Authorization"; WMS §19.
 */
class PlatformBoundaryIT extends TenantServiceITBase {

    @Test
    void tenantTokensAreRefusedByPlatformEndpoints() {
        String tenant = newTenantKey();
        provisioned(tenant);
        String person = personToken(tenant);
        assertThat(get("/v1/tenant", person).statusCode()).isEqualTo(200);
        assertThat(get("/v1/platform/tenants/" + tenant, person).statusCode()).isEqualTo(401);
        assertThat(post("/v1/platform/tenants", person, provisionBody(newTenantKey()), "Idempotency-Key",
                "test-" + UUID.randomUUID()).statusCode()).isEqualTo(401);
    }

    @Test
    void platformTokensAreRefusedByTheTenantEndpoint() {
        assertThat(get("/v1/tenant", operatorToken()).statusCode()).isEqualTo(401);
    }

    @Test
    void thePlatformApiNeedsThePlatformOperatorRole() {
        assertThat(get("/v1/platform/tenants/" + newTenantKey(), platformToken("rollingstone-privileged")).statusCode())
                .isEqualTo(403);
        assertThat(get("/v1/platform/tenants/" + newTenantKey(), null).statusCode()).isEqualTo(401);
    }

    @Test
    void provisioningRequestsAreChecked() {
        assertThat(post("/v1/platform/tenants", operatorToken(), provisionBody(newTenantKey())).statusCode())
                .as("no Idempotency-Key").isEqualTo(400);
        assertThat(post("/v1/platform/tenants", operatorToken(), provisionBody("platform"), "Idempotency-Key",
                "test-" + UUID.randomUUID()).statusCode()).as("reserved key").isEqualTo(400);
        assertThat(post("/v1/platform/tenants", operatorToken(), provisionBody("Not_A_Key"), "Idempotency-Key",
                "test-" + UUID.randomUUID()).statusCode()).as("malformed key").isEqualTo(400);
        assertThat(post("/v1/platform/tenants", operatorToken(), Map.of("tenantKey", newTenantKey(),
                "displayName", "Synthetic", "tier", "ENTERPRISE"), "Idempotency-Key", "test-" + UUID.randomUUID())
                .statusCode()).as("Standard tier only in Phase 3a").isEqualTo(400);
        assertThat(get("/v1/platform/tenants/" + newTenantKey(), operatorToken()).statusCode()).isEqualTo(404);
    }
}

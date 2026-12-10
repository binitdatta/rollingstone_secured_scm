package com.rollingstone.tenantservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/**
 * Suspension and tenant isolation at the tenant service (Phase 3a AC2, AC4): a tenant's people see only their own
 * tenant; suspension needs the current ETag, publishes TenantSuspended, and the tenant's tokens are refused within the
 * measured event lag; a suspended tenant is not provisioned again.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2, §3.1, §6 AC2, AC4; WMS §14, §19 "Concurrency"; DEV-02,
 * DEV-03; FEDRAMP §8.
 */
class SuspensionIT extends TenantServiceITBase {

    @Test
    void eachTenantSeesOnlyItselfAndASuspendedTenantIsRefusedWithinTheLag() {
        String a = newTenantKey();
        String b = newTenantKey();
        provisioned(a);
        provisioned(b);
        String personA = personToken(a);
        String personB = personToken(b);
        assertThat(json(get("/v1/tenant", personA)).path("tenantKey").asString()).isEqualTo(a);
        assertThat(json(get("/v1/tenant", personB)).path("tenantKey").asString()).isEqualTo(b);

        HttpResponse<String> status = get("/v1/platform/tenants/" + a, operatorToken());
        String etag = status.headers().firstValue("ETag").orElseThrow();
        assertThat(post("/v1/platform/tenants/" + a + "/suspend", operatorToken(), null).statusCode())
                .as("If-Match required").isEqualTo(428);
        assertThat(post("/v1/platform/tenants/" + a + "/suspend", operatorToken(), null, "If-Match", "\"v999\"")
                .statusCode()).isEqualTo(412);

        long started = System.nanoTime();
        HttpResponse<String> suspended = post("/v1/platform/tenants/" + a + "/suspend", operatorToken(), null,
                "If-Match", etag);
        assertThat(suspended.statusCode()).isEqualTo(200);
        assertThat(json(suspended).path("status").asString()).isEqualTo("SUSPENDED");
        while (get("/v1/tenant", personA).statusCode() == 200) {
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
            sleep(25);
        }
        Duration lag = Duration.ofNanos(System.nanoTime() - started);
        System.out.printf("Suspension to refused token: %d ms%n", lag.toMillis());
        assertThat(lag).isLessThan(Duration.ofSeconds(5));
        assertThat(get("/v1/tenant", personA).statusCode()).isEqualTo(401);
        assertThat(get("/v1/tenant", personB).statusCode()).as("other tenants are unaffected").isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = ? AND event_type = 'TenantSuspended'", a))
                .isEqualTo(1);

        HttpResponse<String> again = post("/v1/platform/tenants/" + a + "/suspend", operatorToken(), null,
                "If-Match", etag);
        assertThat(again.statusCode()).as("suspending again changes nothing").isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = ? AND event_type = 'TenantSuspended'", a))
                .isEqualTo(1);
        assertThat(provision(a).statusCode()).as("not provisioned again").isEqualTo(409);
        JsonNode audit = JSON.readTree(jdbc.sql("SELECT payload FROM audit_outbox WHERE payload->>'$.action' = ?"
                + " AND payload->>'$.resource' = ? ORDER BY id DESC LIMIT 1").param(1, "tenant.suspend")
                .param(2, "tenant/" + a).query(String.class).single());
        assertThat(audit.path("resource").asString()).isEqualTo("tenant/" + a);
        assertThat(audit.path("tenant").isNull() || audit.path("tenant").isMissingNode()).isTrue();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}

package com.rollingstone.tenantservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenantservice.domain.ProvisioningRun;
import com.rollingstone.tenantservice.domain.ProvisioningStep;
import com.rollingstone.tenantservice.domain.TenantStatus;
import com.rollingstone.tenantservice.persistence.ProvisioningStore;
import com.rollingstone.tenantservice.persistence.TenantStore;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;

/**
 * DEV-02 control 5 for the tenant service. A tenant's token sees only its own tenant and never the platform API; the
 * stores never read or change another tenant's rows, even when handed another tenant's run ID. The platform API is
 * tenant-less by design (DEV-12 point 2): its isolation is that tenant tokens cannot reach it. The coverage gate fails
 * if an endpoint or SQL method has no test here.
 *
 * <p>Implements: DEV-02 control 5; DEV-03; DEV-12 point 2; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC4.
 */
class CrossTenantIT extends TenantServiceITBase {

    @Autowired
    ApplicationContext context;

    @Autowired
    TenantStore tenants;

    @Autowired
    ProvisioningStore runs;

    @Test
    @CrossTenantTest(endpoints = { "GET /v1/tenant", "POST /v1/platform/tenants", "GET /v1/platform/tenants/{tenantKey}",
            "POST /v1/platform/tenants/{tenantKey}/suspend" })
    void aTenantTokenSeesItsOwnTenantOnly() {
        String a = newTenantKey();
        String b = newTenantKey();
        provisioned(a);
        provisioned(b);
        String person = personToken(a);
        // X-Tenant-ID is never a source of tenant context (FEDRAMP §8).
        assertThat(json(send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/tenant"))
                .header("Authorization", "Bearer " + person).header("X-Tenant-ID", b).GET().build()))
                .get("tenantKey").asString()).isEqualTo(a);
        assertThat(get("/v1/platform/tenants/" + b, person).statusCode()).isEqualTo(401);
        assertThat(post("/v1/platform/tenants/" + b + "/suspend", person, null, "If-Match", "\"1\"").statusCode())
                .isEqualTo(401);
        assertThat(post("/v1/platform/tenants", person, provisionBody(newTenantKey()), "Idempotency-Key",
                "test-" + UUID.randomUUID()).statusCode()).isEqualTo(401);
        assertThat(json(get("/v1/platform/tenants/" + b, operatorToken())).get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    @CrossTenantTest(sqlAccess = { "TenantStore#find", "TenantStore#insert", "TenantStore#transition",
            "TenantStore#featureFlags" })
    void theTenantStoreKeepsTenantsApart() {
        TenantKey a = TenantKey.of(newTenantKey());
        TenantKey b = TenantKey.of(newTenantKey());
        Instant now = Instant.now();
        tenants.insert(a, "Synthetic A", "STANDARD", "cell-1", "rollingstone-" + a.value(), "issuer-a", "hash-a", now);
        jdbc.sql("INSERT INTO tenant_feature_flag (tenant_id, flag, enabled, updated_at) VALUES (?, 'cross-tenant-probe', TRUE, NOW(6))")
                .param(1, a.value()).update();

        assertThat(tenants.find(b)).isEmpty();
        assertThat(tenants.featureFlags(b)).isEmpty();
        assertThat(tenants.transition(b, 1, TenantStatus.PROVISIONING, TenantStatus.ACTIVE, now)).isFalse();
        assertThat(tenants.find(a).orElseThrow().status()).isEqualTo(TenantStatus.PROVISIONING);
        assertThat(tenants.featureFlags(a)).containsEntry("cross-tenant-probe", true);
    }

    @Test
    @CrossTenantTest(sqlAccess = { "ProvisioningStore#start", "ProvisioningStore#latest", "ProvisioningStore#isAttemptOf",
            "ProvisioningStore#claim", "ProvisioningStore#release", "ProvisioningStore#recordError",
            "ProvisioningStore#complete", "ProvisioningStore#fail", "ProvisioningStore#recordStep",
            "ProvisioningStore#reopen" })
    void theProvisioningStoreIgnoresAnotherTenantsRun() {
        TenantKey a = TenantKey.of(newTenantKey());
        TenantKey b = TenantKey.of(newTenantKey());
        Instant now = Instant.now();
        for (TenantKey tenant : new TenantKey[] { a, b }) {
            tenants.insert(tenant, "Synthetic", "STANDARD", "cell-1", "rollingstone-" + tenant.value(), "issuer",
                    "hash", now);
        }
        ProvisioningRun runA = runs.start(a, 1, "key-a-" + UUID.randomUUID(), "operator", now);
        runs.recordStep(a, runA.runId(), ProvisioningStep.RESERVE_KEY, true, "reserved", now, now);
        runs.start(b, 1, "key-b-" + UUID.randomUUID(), "operator", now);

        assertThat(runs.isAttemptOf(b, runA.runId())).isFalse();
        assertThat(runs.claim(b, runA.runId(), "intruder", now, now.plusSeconds(60))).isFalse();
        runs.release(b, runA.runId(), "intruder");
        runs.recordError(b, runA.runId(), "intruder error", now);
        runs.complete(b, runA.runId(), now);
        runs.fail(b, runA.runId(), "intruder failure", true, now);
        // A step row must belong to a run of its own tenant (fk_provisioning_step_run).
        assertThatThrownBy(() -> runs.recordStep(b, runA.runId(), ProvisioningStep.RESERVE_KEY, false, "intruder", now,
                now)).isInstanceOf(DataIntegrityViolationException.class);

        ProvisioningRun after = runs.latest(a).orElseThrow();
        assertThat(after.status()).isEqualTo(ProvisioningRun.Status.RUNNING);
        assertThat(after.lastError()).isNull();
        assertThat(after.steps()).singleElement().satisfies(step -> {
            assertThat(step.status()).isEqualTo("DONE");
            assertThat(step.detail()).isEqualTo("reserved");
        });
        assertThat(runs.latest(b).orElseThrow().runId()).isNotEqualTo(runA.runId());
        assertThat(runs.claim(a, runA.runId(), "owner", now, now.plusSeconds(60))).isTrue();

        runs.complete(a, runA.runId(), now);
        assertThat(runs.reopen(b, runA.runId(), now)).isFalse();
        assertThat(runs.latest(a).orElseThrow().status()).isEqualTo(ProvisioningRun.Status.COMPLETED);
        assertThat(runs.reopen(a, runA.runId(), now)).isTrue();
    }

    @Test
    void everyEndpointAndSqlMethodHasACrossTenantTest() {
        CrossTenantCoverage.Report report = CrossTenantCoverage.analyze(context, "com.rollingstone.tenantservice",
                "com.rollingstone.tenantservice");
        assertThat(report.required()).contains("GET /v1/tenant", "sql ProvisioningStore#recordStep");
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.tenantservice", "com.rollingstone.tenantservice");
    }
}

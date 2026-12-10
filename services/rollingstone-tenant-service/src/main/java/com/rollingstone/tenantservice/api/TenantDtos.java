package com.rollingstone.tenantservice.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.tenantservice.domain.ProvisioningRun;
import com.rollingstone.tenantservice.domain.Tenant;

/**
 * The tenant API's request and response bodies.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; WMS §19.
 */
public final class TenantDtos {

    public static final String TENANT_KEY = "[a-z0-9][a-z0-9-]{0,62}";

    private TenantDtos() {
    }

    /** {@code POST /v1/platform/tenants}. Phase 3a offers the Standard tier only. */
    public record ProvisionRequest(
            @NotBlank @Pattern(regexp = TENANT_KEY) String tenantKey,
            @NotBlank @Size(max = 128) @Pattern(regexp = "[\\p{L}\\p{N} .,&'()-]{1,128}") String displayName,
            @Pattern(regexp = "STANDARD") String tier) {

        public String tierOrDefault() {
            return tier == null ? Tenant.STANDARD : tier;
        }
    }

    public record StepView(String step, String status, String detail, int attempts, Instant startedAt,
            Instant finishedAt) {
    }

    public record RunView(String runId, int attempt, String status, String lastError, Boolean realmRemoved,
            Instant createdAt, Instant completedAt, List<StepView> steps) {

        static RunView of(ProvisioningRun run) {
            return run == null ? null : new RunView(run.runId(), run.attempt(), run.status().name(), run.lastError(),
                    run.realmRemoved(), run.createdAt(), run.completedAt(), run.steps().stream()
                            .map(step -> new StepView(step.step().name(), step.status(), step.detail(), step.attempts(),
                                    step.startedAt(), step.finishedAt()))
                            .toList());
        }
    }

    /** A tenant as platform operators see it. */
    public record TenantView(String tenantKey, String displayName, String status, String tier, String cell, String realm,
            String issuer, long version, Instant createdAt, Instant activatedAt, Instant suspendedAt, RunView provisioning) {

        static TenantView of(Tenant tenant, ProvisioningRun run) {
            return new TenantView(tenant.tenantKey(), tenant.displayName(), tenant.status().name(), tenant.tier(),
                    tenant.cell(), tenant.realm(), tenant.issuer(), tenant.version(), tenant.createdAt(),
                    tenant.activatedAt(), tenant.suspendedAt(), RunView.of(run));
        }
    }

    /** Shown once: the response that carries it is never stored, and it is sent with {@code Cache-Control: no-store}. */
    public record AdministratorView(String username, String temporaryPassword, String notice) {

        @Override
        public String toString() {
            return "AdministratorView[username=" + username + ", temporaryPassword=<redacted>]";
        }
    }

    public record ProvisionResponse(String outcome, TenantView tenant, AdministratorView administrator) {
    }

    /** {@code GET /v1/tenant}: what the portal shows a tenant's own users. */
    public record TenantSelfView(String tenantKey, String displayName, String tier, Map<String, Boolean> featureFlags) {
    }
}

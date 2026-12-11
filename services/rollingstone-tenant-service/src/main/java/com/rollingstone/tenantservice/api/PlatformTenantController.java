package com.rollingstone.tenantservice.api;

import java.net.URI;
import java.util.regex.Pattern;

import jakarta.validation.Valid;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.messaging.outbox.OutboxRelay;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenantservice.api.TenantDtos.AdministratorView;
import com.rollingstone.tenantservice.api.TenantDtos.ProvisionRequest;
import com.rollingstone.tenantservice.api.TenantDtos.ProvisionResponse;
import com.rollingstone.tenantservice.api.TenantDtos.TenantView;
import com.rollingstone.tenantservice.domain.Tenant;
import com.rollingstone.tenantservice.domain.TenantProblems;
import com.rollingstone.tenantservice.persistence.ProvisioningStore;
import com.rollingstone.tenantservice.persistence.TenantStore;
import com.rollingstone.tenantservice.provisioning.TenantLifecycle;
import com.rollingstone.tenantservice.provisioning.TenantProvisioner;

/**
 * The platform API (DEV-12 point 2): reachable only with a token from the tenant-less {@code rollingstone-platform}
 * realm (the security starter accepts no other issuer on {@code /v1/platform/**}) and only with the
 * {@code platform-operator} role, which requires a passkey at sign-in (FEDRAMP §4 "Administration").
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 "Platform API"; WMS §14 "Provisioning", §19; FEDRAMP §4,
 * §5 "Authorization"; DEV-12.
 */
@RestController
@Validated
@RequestMapping("/v1/platform/tenants")
public class PlatformTenantController {

    static final String PLATFORM_OPERATOR = "hasRole('platform-operator') and principal.tenantKey() == null";
    static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");
    static final String ADMINISTRATOR_NOTICE = "Shown once and never stored. Give it to the tenant's administrator "
            + "through an authorized channel; they must set a new password and register a passkey at first sign-in.";

    private static final Logger log = LoggerFactory.getLogger(PlatformTenantController.class);

    private final TenantProvisioner provisioner;
    private final TenantLifecycle lifecycle;
    private final TenantStore tenants;
    private final ProvisioningStore runs;
    private final OutboxRelay relay;

    public PlatformTenantController(TenantProvisioner provisioner, TenantLifecycle lifecycle, TenantStore tenants,
            ProvisioningStore runs, OutboxRelay relay) {
        this.provisioner = provisioner;
        this.lifecycle = lifecycle;
        this.tenants = tenants;
        this.runs = runs;
        this.relay = relay;
    }

    /** Provisions a tenant, or resumes or confirms an earlier request for it (decision D4). */
    @PostMapping
    @PreAuthorize(PLATFORM_OPERATOR)
    public ResponseEntity<ProvisionResponse> provision(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ProvisionRequest request, @AuthenticationPrincipal RollingstonePrincipal operator) {
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw TenantProblems.idempotencyKeyRequired();
        }
        TenantKey tenant = TenantKey.of(request.tenantKey());
        TenantProvisioner.Result result = provisioner.provision(tenant, request.displayName(), request.tierOrDefault(),
                idempotencyKey, operator.subject());
        HttpStatus status = switch (result.outcome()) {
            case COMPLETED -> HttpStatus.CREATED;
            case ALREADY_PROVISIONED, UPDATED -> HttpStatus.OK;
            case RESUMABLE -> HttpStatus.ACCEPTED;
        };
        AdministratorView administrator = result.administrator() == null ? null
                : new AdministratorView(result.administrator().username(), result.administrator().temporaryPassword(),
                        ADMINISTRATOR_NOTICE);
        return ResponseEntity.status(status)
                .location(URI.create("/v1/platform/tenants/" + tenant.value()))
                .eTag(result.tenant().etag())
                .cacheControl(CacheControl.noStore())
                .body(new ProvisionResponse(result.outcome().name(), TenantView.of(result.tenant(), result.run()),
                        administrator));
    }

    @GetMapping("/{tenantKey}")
    @PreAuthorize(PLATFORM_OPERATOR)
    public ResponseEntity<TenantView> tenant(@PathVariable @jakarta.validation.constraints.Pattern(
            regexp = TenantDtos.TENANT_KEY) String tenantKey) {
        TenantKey tenant = TenantKey.of(tenantKey);
        Tenant found = tenants.find(tenant).orElseThrow(TenantProblems::notFound);
        return ResponseEntity.ok().eTag(found.etag()).body(TenantView.of(found, runs.latest(tenant).orElse(null)));
    }

    /** Suspends the tenant (If-Match); every service stops trusting its tokens within the event lag. */
    @PostMapping("/{tenantKey}/suspend")
    @PreAuthorize(PLATFORM_OPERATOR)
    public ResponseEntity<TenantView> suspend(@PathVariable @jakarta.validation.constraints.Pattern(
            regexp = TenantDtos.TENANT_KEY) String tenantKey,
            @RequestHeader(name = "If-Match", required = false) String ifMatch) {
        TenantKey tenant = TenantKey.of(tenantKey);
        Tenant suspended = lifecycle.suspend(tenant, ifMatch);
        try {
            relay.relayTenant(tenant); // now, rather than at the next scheduled run
        }
        catch (RuntimeException ex) {
            log.warn("TenantSuspended for {} stays in the outbox for the scheduled relay ({})", tenant.value(),
                    ex.getClass().getSimpleName());
        }
        return ResponseEntity.ok().eTag(suspended.etag())
                .body(TenantView.of(suspended, runs.latest(tenant).orElse(null)));
    }
}

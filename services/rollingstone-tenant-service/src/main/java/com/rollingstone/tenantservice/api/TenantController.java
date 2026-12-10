package com.rollingstone.tenantservice.api;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.tenant.TenantContext;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenantservice.api.TenantDtos.TenantSelfView;
import com.rollingstone.tenantservice.domain.Tenant;
import com.rollingstone.tenantservice.domain.TenantProblems;
import com.rollingstone.tenantservice.persistence.TenantStore;

/**
 * The caller's own tenant, for the portal: name, tier and feature flags. The tenant is the validated issuer's realm and
 * nothing else (DEV-03; FEDRAMP §8); platform tokens are refused here.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 "Tenant API"; WMS §02 "Control plane"; DEV-03.
 */
@RestController
public class TenantController {

    private final TenantStore tenants;

    public TenantController(TenantStore tenants) {
        this.tenants = tenants;
    }

    @GetMapping("/v1/tenant")
    @PreAuthorize("isAuthenticated() and principal.tenantKey() != null")
    public TenantSelfView tenant() {
        TenantKey tenant = TenantContext.require();
        Tenant found = tenants.find(tenant).orElseThrow(TenantProblems::notFound);
        return new TenantSelfView(found.tenantKey(), found.displayName(), found.tier(), tenants.featureFlags(tenant));
    }
}

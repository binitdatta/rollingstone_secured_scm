package com.rollingstone.tenantservice.domain;

/**
 * The provisioning steps, in order (decision D4). Each is idempotent: on resume, a step that already took effect
 * recognises its own work. A failure before {@link #ACTIVATE} took effect removes the realm this provisioning created.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 "Provisioning steps"; WMS §14 "Provisioning".
 */
public enum ProvisioningStep {
    /** Validate the key; make sure no realm by that name exists that this provisioning did not create. */
    RESERVE_KEY,
    /** Render the realm from the reviewed template and create it through the Admin API (DEV-12). */
    CREATE_REALM,
    /** The realm's discovery document names the expected issuer, and it signs with RSA of at least 3072 bits. */
    VERIFY_REALM,
    /** The first tenant administrator, with a one-time temporary password and a passkey required at first sign-in. */
    CREATE_ADMINISTRATOR,
    /** Mark the tenant active and publish TenantActivated; done when this service's own allowlist trusts the issuer. */
    ACTIVATE,
    /** This service obtains a workload token in the new realm (DEV-12), which the next step uses. */
    WORKLOAD_ACCESS,
    /**
     * The first administrator gets scope ALL through rollingstone-access-service (ADR-0006 §4), once: roles never imply
     * scope, and nobody sets their own. A realm created from template version 2 first gets the template's
     * access.bootstrap client scope for this service's workload client.
     */
    ADMINISTRATOR_SCOPE,
    /**
     * The realm's default role grants nothing (DEV-05; template "Default roles: intentionally empty"). Keycloak adds
     * offline_access, uma_authorization and the account roles to it when a realm is created through the Admin API,
     * whatever the representation says; this step removes them. Last, so earlier tenants get it on re-provisioning.
     */
    RESTRICT_DEFAULT_ROLE;

    public boolean beforeActivation() {
        return ordinal() < ACTIVATE.ordinal();
    }
}

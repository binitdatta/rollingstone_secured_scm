package com.rollingstone.tenantservice.provisioning;

/**
 * A provisioning step found something it must not continue past. The message is recorded on the step and returned to
 * the platform operator, so it names no secret and no other tenant's data.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; FEDRAMP §5 "sanitized errors".
 */
public class ProvisioningFailure extends RuntimeException {

    public ProvisioningFailure(String message) {
        super(message);
    }
}

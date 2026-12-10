package com.rollingstone.tenantservice.domain;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Business errors as problem+json (WMS §19). Details never include another tenant's data or Keycloak internals.
 *
 * <p>Implements: WMS §19 "Request controls", "Concurrency"; FEDRAMP §5 "sanitized errors".
 */
public final class TenantProblems {

    private TenantProblems() {
    }

    public static ErrorResponseException notFound() {
        return problem(HttpStatus.NOT_FOUND, "Not found", "No such tenant.");
    }

    public static ErrorResponseException invalidKey() {
        return problem(HttpStatus.BAD_REQUEST, "Invalid tenant key",
                "A tenant key is 1-63 lower-case letters, digits and hyphens, starting with a letter or digit, and is "
                        + "not reserved (platform).");
    }

    public static ErrorResponseException differentRequest() {
        return problem(HttpStatus.CONFLICT, "Tenant exists",
                "This tenant key is already taken, with a different name or tier.");
    }

    public static ErrorResponseException suspended() {
        return problem(HttpStatus.CONFLICT, "Tenant suspended", "The tenant is suspended; provisioning is not repeated.");
    }

    public static ErrorResponseException inProgress() {
        return problem(HttpStatus.CONFLICT, "Provisioning in progress",
                "Another request is provisioning this tenant. Check its status, then retry.");
    }

    public static ErrorResponseException notActive() {
        return problem(HttpStatus.CONFLICT, "Tenant not active", "Only an active tenant can be suspended.");
    }

    public static ErrorResponseException idempotencyKeyRequired() {
        return problem(HttpStatus.BAD_REQUEST, "Idempotency key required",
                "An Idempotency-Key header (8-128 characters: letters, digits, '.', '_', '-', ':') is required.");
    }

    public static ErrorResponseException preconditionRequired() {
        return problem(HttpStatus.PRECONDITION_REQUIRED, "Precondition required",
                "This operation requires an If-Match header with the tenant's current ETag.");
    }

    public static ErrorResponseException preconditionFailed() {
        return problem(HttpStatus.PRECONDITION_FAILED, "Precondition failed",
                "The tenant has changed since the ETag in If-Match was issued.");
    }

    /** Provisioning failed before activation, so the tenant was never trusted. */
    public static ErrorResponseException provisioningFailed(ProvisioningRun run, ProvisioningStep step) {
        ErrorResponseException error = problem(HttpStatus.BAD_GATEWAY, "Provisioning failed",
                "Provisioning failed at " + step + ". " + (run.realmRemoved() == null
                        ? "No realm had been created."
                        : run.realmRemoved() ? "The realm it created was removed."
                                : "The realm it created could not be removed yet; the next attempt removes it first.")
                        + " Retry to start a new attempt.");
        error.getBody().setProperty("runId", run.runId());
        error.getBody().setProperty("attempt", run.attempt());
        error.getBody().setProperty("failedStep", step.name());
        return error;
    }

    private static ErrorResponseException problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return new ErrorResponseException(status, problem, null);
    }
}

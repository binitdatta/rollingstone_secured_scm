package com.rollingstone.facility.domain;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

import com.rollingstone.tenant.TenantResourceNotFoundException;

/**
 * Problem responses of the facility API (RFC 9457). Details never echo identifiers of other tenants or warehouses.
 *
 * <p>Implements: WMS §19 "Request controls", "Concurrency"; ADR-0002.
 */
public final class FacilityProblems {

    private FacilityProblems() {
    }

    /**
     * No such resource in the caller's tenant and scope. It is the very exception the policy throws for a resource
     * out of scope, and the tenant filter for another tenant's: all three answers are identical (ADR-0002, ADR-0006).
     */
    public static ErrorResponseException notFound() {
        return new TenantResourceNotFoundException();
    }

    public static ErrorResponseException exists(String what) {
        return problem(HttpStatus.CONFLICT, "Already exists", what + " with this code already exists.");
    }

    public static ErrorResponseException invalid(String detail) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", detail);
    }

    public static ErrorResponseException conflict(String detail) {
        return problem(HttpStatus.CONFLICT, "Conflict", detail);
    }

    public static ErrorResponseException preconditionRequired() {
        return problem(HttpStatus.PRECONDITION_REQUIRED, "Precondition required",
                "This operation requires an If-Match header with the current ETag.");
    }

    public static ErrorResponseException preconditionFailed() {
        return problem(HttpStatus.PRECONDITION_FAILED, "Precondition failed",
                "The resource has changed since the ETag in If-Match was issued.");
    }

    public static ErrorResponseException idempotencyKeyRequired() {
        return problem(HttpStatus.BAD_REQUEST, "Idempotency key required",
                "An Idempotency-Key header (8-128 characters: letters, digits, '.', '_', '-', ':') is required.");
    }

    public static ErrorResponseException idempotencyKeyReused() {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Idempotency key reused",
                "This Idempotency-Key was used for a different request.");
    }

    private static ErrorResponseException problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return new ErrorResponseException(status, problem, null);
    }
}

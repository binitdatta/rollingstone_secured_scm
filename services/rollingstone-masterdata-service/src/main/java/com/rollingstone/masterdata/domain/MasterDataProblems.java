package com.rollingstone.masterdata.domain;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

import com.rollingstone.tenant.TenantResourceNotFoundException;

/**
 * Problem responses of the master-data API (RFC 9457). Details never echo identifiers of other tenants.
 *
 * <p>Implements: WMS §19 "Request controls", "Concurrency"; ADR-0002; ADR-0006 §5.
 */
public final class MasterDataProblems {

    private MasterDataProblems() {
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

    /** At most one pending change per item or partner (ADR-0006 §5). */
    public static ErrorResponseException pending() {
        return problem(HttpStatus.CONFLICT, "Change pending",
                "A change to this record is waiting for approval; it is approved, rejected or withdrawn first.");
    }

    public static ErrorResponseException decided() {
        return problem(HttpStatus.CONFLICT, "Already decided", "This change request is no longer pending.");
    }

    /** The record's sensitive values are no longer those the change was proposed against. */
    public static ErrorResponseException stale() {
        return problem(HttpStatus.CONFLICT, "Change out of date",
                "The record changed since this change was proposed; reject it and propose the change again.");
    }

    private static ErrorResponseException problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return new ErrorResponseException(status, problem, null);
    }
}

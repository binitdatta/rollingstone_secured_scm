package com.rollingstone.inventory.domain;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Business errors as problem+json (WMS §19 "Concurrency": explicit conflict and validation errors). Details never
 * include another tenant's data.
 *
 * <p>Implements: WMS §19 "Request controls", "Concurrency"; FEDRAMP §5 "sanitized errors".
 */
public final class InventoryProblems {

    private InventoryProblems() {
    }

    public static ErrorResponseException insufficientInventory(long available, long requested) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "Only " + available + " available; " + requested + " requested. Use allowPartial to reserve what is available.");
        problem.setTitle("Insufficient inventory");
        problem.setProperty("available", available);
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    public static ErrorResponseException idempotencyKeyReused() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "This Idempotency-Key was already used with a different request.");
        problem.setTitle("Idempotency key reused");
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    public static ErrorResponseException idempotencyKeyRequired() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "An Idempotency-Key header (8-128 characters: letters, digits, '.', '_', '-', ':') is required.");
        problem.setTitle("Idempotency key required");
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }

    public static ErrorResponseException preconditionRequired() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.PRECONDITION_REQUIRED,
                "This operation requires an If-Match header with the resource's current ETag.");
        problem.setTitle("Precondition required");
        return new ErrorResponseException(HttpStatus.PRECONDITION_REQUIRED, problem, null);
    }

    public static ErrorResponseException preconditionFailed() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.PRECONDITION_FAILED,
                "The resource has changed since the ETag in If-Match was issued.");
        problem.setTitle("Precondition failed");
        return new ErrorResponseException(HttpStatus.PRECONDITION_FAILED, problem, null);
    }
}

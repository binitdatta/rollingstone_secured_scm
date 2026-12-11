package com.rollingstone.access.domain;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Problem responses of the access API (RFC 9457). Details never echo identifiers, scopes or token contents.
 *
 * <p>Implements: WMS §19 "Request controls", "Concurrency"; ADR-0002.
 */
public final class AccessProblems {

    private AccessProblems() {
    }

    /** No such user in the caller's realm: also what another tenant's user looks like (ADR-0002). */
    public static ErrorResponseException userNotFound() {
        return problem(HttpStatus.NOT_FOUND, "Not found", "The resource does not exist.");
    }

    public static ErrorResponseException roleNotFound() {
        return problem(HttpStatus.NOT_FOUND, "Not found", "No such role in the role catalog.");
    }

    public static ErrorResponseException privilegedRole() {
        return problem(HttpStatus.FORBIDDEN, "Privileged role",
                "Privileged roles are not granted or revoked through this API.");
    }

    public static ErrorResponseException invalidScopes(String reason) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid scopes", reason);
    }

    public static ErrorResponseException userDisabled() {
        return problem(HttpStatus.CONFLICT, "User disabled", "The user is disabled; their scopes cannot be changed.");
    }

    public static ErrorResponseException preconditionRequired() {
        return problem(HttpStatus.PRECONDITION_REQUIRED, "Precondition required",
                "This operation requires an If-Match header with the user's current ETag.");
    }

    public static ErrorResponseException preconditionFailed() {
        return problem(HttpStatus.PRECONDITION_FAILED, "Precondition failed",
                "The user's access has changed since the ETag in If-Match was issued.");
    }

    public static ErrorResponseException identityProviderUnavailable() {
        return problem(HttpStatus.BAD_GATEWAY, "Identity provider unavailable",
                "Keycloak did not complete the request. Nothing was changed in Rollingstone; retry.");
    }

    private static ErrorResponseException problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return new ErrorResponseException(status, problem, null);
    }
}

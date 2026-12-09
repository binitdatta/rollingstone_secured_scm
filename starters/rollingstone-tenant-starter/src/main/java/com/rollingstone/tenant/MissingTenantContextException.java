package com.rollingstone.tenant;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Raised when tenant-scoped work is attempted without a tenant from a validated token. The request is rejected; it is
 * never processed tenant-less (fail closed).
 *
 * <p>Implements: DEV-02; DEV-12 (platform tokens have no tenant); FEDRAMP §8.
 */
public class MissingTenantContextException extends ErrorResponseException {

    private static final long serialVersionUID = 1L;

    public MissingTenantContextException() {
        super(HttpStatus.FORBIDDEN, ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                "This operation requires a tenant-scoped access token."), null);
    }
}

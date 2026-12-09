package com.rollingstone.tenant;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * A resource that does not exist <em>for the caller's tenant</em>. Cross-tenant access is reported exactly like a
 * missing resource (404), so callers cannot learn whether another tenant's resource exists (ADR-0002).
 *
 * <p>Implements: DEV-02 control 2; FEDRAMP §8; ADR-0002.
 */
public class TenantResourceNotFoundException extends ErrorResponseException {

    private static final long serialVersionUID = 1L;

    public TenantResourceNotFoundException() {
        super(HttpStatus.NOT_FOUND, ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                "The resource does not exist."), null);
    }
}

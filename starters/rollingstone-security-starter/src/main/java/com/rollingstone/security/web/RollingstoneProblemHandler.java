package com.rollingstone.security.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Sanitized RFC 9457 problem responses for every MVC error. Unexpected exceptions become a generic 500 with the
 * correlation ID only; details stay in the server log. Security exceptions are rethrown so Spring Security's
 * handlers (and the audit) see them.
 *
 * <p>Implements: FEDRAMP §5 "Web/API hardening" (sanitized errors); WMS §19 "Concurrency" (explicit errors).
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class RollingstoneProblemHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(RollingstoneProblemHandler.class);

    @ExceptionHandler({ AccessDeniedException.class, AuthenticationException.class })
    public void rethrowSecurityException(RuntimeException ex) {
        throw ex;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail unexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "An unexpected error occurred.");
        CorrelationId.current().ifPresent(id -> problem.setProperty("correlationId", id));
        return problem;
    }
}

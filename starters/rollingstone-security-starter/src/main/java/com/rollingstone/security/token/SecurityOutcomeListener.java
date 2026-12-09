package com.rollingstone.security.token;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

/**
 * Callback for authentication and authorization outcomes, so the audit starter can record them without the security
 * starter depending on it. Implementations must not throw for an audit failure on the request path; they raise an
 * alert instead (FEDRAMP §10 "Protection").
 *
 * <p>Implements: FEDRAMP §10 "Coverage" (authentication, authorization); docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
public interface SecurityOutcomeListener {

    default void authenticationSucceeded(HttpServletRequest request, RollingstoneAuthenticationToken authentication) {
    }

    default void authenticationFailed(HttpServletRequest request, AuthenticationException exception) {
    }

    default void accessDenied(HttpServletRequest request, Authentication authentication,
            AccessDeniedException exception) {
    }
}

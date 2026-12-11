package com.rollingstone.security.web;

import java.io.IOException;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import com.rollingstone.security.token.RollingstoneAuthenticationManagerResolver;
import com.rollingstone.security.token.SecurityOutcomeListener;

/**
 * 401 handling for bearer and DPoP requests: notifies {@link SecurityOutcomeListener}s (audit), then writes a sanitized
 * problem document with the matching {@code WWW-Authenticate} challenge. The reason for the failure is never returned.
 *
 * <p>Implements: FEDRAMP §5 "Web/API hardening", §10 "Coverage"; DEV-05; docs/plan/PHASE-2-FOUNDATION.md §2.1, §2.4.
 */
public class RollingstoneAuthenticationEntryPoint implements AuthenticationEntryPoint, AuthenticationFailureHandler {

    private static final Logger log = LoggerFactory.getLogger(RollingstoneAuthenticationEntryPoint.class);

    private final List<SecurityOutcomeListener> listeners;

    public RollingstoneAuthenticationEntryPoint(List<SecurityOutcomeListener> listeners) {
        this.listeners = List.copyOf(listeners);
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        for (SecurityOutcomeListener listener : listeners) {
            try {
                listener.authenticationFailed(request, exception);
            }
            catch (RuntimeException ex) {
                log.error("Security outcome listener failed for an authentication failure", ex);
            }
        }
        writeUnauthorized(request, response, exception);
    }

    /** The 401 response alone, without notifying listeners: for callers that audited the refusal themselves. */
    public void writeUnauthorized(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) throws IOException {
        boolean dpop = RollingstoneAuthenticationManagerResolver.usesDpopScheme(request);
        String scheme = dpop ? "DPoP" : "Bearer";
        StringBuilder challenge = new StringBuilder(scheme);
        if (exception instanceof OAuth2AuthenticationException) {
            challenge.append(" error=\"").append(dpop ? "invalid_dpop_proof" : "invalid_token").append('"');
        }
        if (dpop) {
            challenge.append(challenge.length() > scheme.length() ? ", " : " ").append("algs=\"ES256 RS256 PS256\"");
        }
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge.toString());
        ProblemResponses.write(response, HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized",
                "Authentication is required, or the access token is not valid for this service.");
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) throws IOException {
        commence(request, response, exception);
    }
}

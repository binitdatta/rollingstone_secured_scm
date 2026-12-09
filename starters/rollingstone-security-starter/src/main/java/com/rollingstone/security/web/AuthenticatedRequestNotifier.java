package com.rollingstone.security.web;

import java.io.IOException;
import java.util.List;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.SecurityOutcomeListener;

/**
 * Runs after bearer and DPoP authentication have both completed, and reports a successful authentication once per
 * request to the {@link SecurityOutcomeListener}s (audit of authentication success).
 *
 * <p>Implements: FEDRAMP §10 "Coverage"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Captured automatically".
 */
public class AuthenticatedRequestNotifier extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuthenticatedRequestNotifier.class);

    private final List<SecurityOutcomeListener> listeners;

    public AuthenticatedRequestNotifier(List<SecurityOutcomeListener> listeners) {
        this.listeners = List.copyOf(listeners);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof RollingstoneAuthenticationToken token) {
            for (SecurityOutcomeListener listener : listeners) {
                try {
                    listener.authenticationSucceeded(request, token);
                }
                catch (RuntimeException ex) {
                    log.error("Security outcome listener failed for an authentication success", ex);
                }
            }
        }
        chain.doFilter(request, response);
    }
}

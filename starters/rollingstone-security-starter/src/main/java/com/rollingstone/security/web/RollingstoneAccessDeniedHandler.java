package com.rollingstone.security.web;

import java.io.IOException;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;

import com.rollingstone.security.token.SecurityOutcomeListener;

/**
 * 403 handling: notifies {@link SecurityOutcomeListener}s (audit) and writes a sanitized problem document.
 *
 * <p>Implements: FEDRAMP §5 "Authorization", §10 "Coverage"; docs/plan/PHASE-2-FOUNDATION.md §2.1, §2.4.
 */
public class RollingstoneAccessDeniedHandler implements AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(RollingstoneAccessDeniedHandler.class);

    private final List<SecurityOutcomeListener> listeners;

    public RollingstoneAccessDeniedHandler(List<SecurityOutcomeListener> listeners) {
        this.listeners = List.copyOf(listeners);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
            throws IOException {
        for (SecurityOutcomeListener listener : listeners) {
            try {
                listener.accessDenied(request, SecurityContextHolder.getContext().getAuthentication(), exception);
            }
            catch (RuntimeException ex) {
                log.error("Security outcome listener failed for an access denial", ex);
            }
        }
        ProblemResponses.write(response, HttpServletResponse.SC_FORBIDDEN, "Forbidden",
                "The caller is not permitted to perform this operation.");
    }
}

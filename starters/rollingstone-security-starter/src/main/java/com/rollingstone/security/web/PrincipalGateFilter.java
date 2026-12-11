package com.rollingstone.security.web;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.SecurityOutcomeListener;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Applies every {@link PrincipalGate} to the authenticated caller. A refusal clears the security context and answers
 * 401. The refusal is reported to the {@link SecurityOutcomeListener}s with the caller and the reason (audit). A gate that throws refuses too (fail closed).
 *
 * <p>Implements: ADR-0006 §3; FEDRAMP §4, §10.
 */
public class PrincipalGateFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(PrincipalGateFilter.class);

    private final List<PrincipalGate> gates;
    private final RollingstoneAuthenticationEntryPoint entryPoint;
    private final List<SecurityOutcomeListener> listeners;

    public PrincipalGateFilter(List<PrincipalGate> gates, RollingstoneAuthenticationEntryPoint entryPoint,
            List<SecurityOutcomeListener> listeners) {
        this.gates = List.copyOf(gates);
        this.entryPoint = entryPoint;
        this.listeners = List.copyOf(listeners);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!gates.isEmpty() && SecurityContextHolder.getContext().getAuthentication()
                instanceof RollingstoneAuthenticationToken token) {
            for (PrincipalGate gate : gates) {
                Optional<String> reason;
                try {
                    reason = gate.refuse(token.rollingstonePrincipal());
                }
                catch (RuntimeException ex) {
                    log.error("Principal gate {} failed; refusing the request", gate.getClass().getSimpleName(), ex);
                    reason = Optional.of("gate-failure");
                }
                if (reason.isPresent()) {
                    for (SecurityOutcomeListener listener : listeners) {
                        try {
                            listener.principalRefused(request, token, reason.get());
                        }
                        catch (RuntimeException ex) {
                            log.error("Security outcome listener failed for a refused principal", ex);
                        }
                    }
                    SecurityContextHolder.clearContext();
                    entryPoint.writeUnauthorized(request, response, new DisabledException(reason.get()));
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }
}

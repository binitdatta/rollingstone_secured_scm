package com.rollingstone.tenant;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts the validated tenant into the logging MDC after Spring Security has run (DEV-02 control 6: tenant scope on logs).
 *
 * <p>Implements: DEV-02 control 6; WMS §14 "Isolation" (logs).
 */
public class TenantMdcFilter extends OncePerRequestFilter {

    public static final String MDC_KEY = "tenant";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        TenantContext.current().ifPresent(tenant -> MDC.put(MDC_KEY, tenant.value()));
        try {
            chain.doFilter(request, response);
        }
        finally {
            MDC.remove(MDC_KEY);
        }
    }
}

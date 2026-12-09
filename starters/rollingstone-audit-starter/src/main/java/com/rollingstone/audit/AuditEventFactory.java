package com.rollingstone.audit;

import java.time.Clock;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.rollingstone.audit.AuditEvent.AuditOutcome;
import com.rollingstone.audit.AuditEvent.AuthorizationDecision;
import com.rollingstone.security.config.RollingstoneSecurityProperties;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.security.web.CorrelationId;

/**
 * Builds {@link AuditEvent}s from the validated principal and the current request. The tenant comes only from the
 * validated token (FEDRAMP §8); the device is the DPoP key thumbprint, never a hardware identifier.
 *
 * <p>Implements: FEDRAMP §10 "Event schema"; docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
public class AuditEventFactory {

    private final String serviceName;
    private final String policyVersion;
    private final Clock clock;

    public AuditEventFactory(RollingstoneSecurityProperties properties, Clock clock) {
        this.serviceName = properties.getServiceName();
        this.policyVersion = properties.getPolicyVersion();
        this.clock = clock;
    }

    public AuditEvent create(Authentication authentication, HttpServletRequest request, String eventType, String action,
            String resource, AuthorizationDecision decision, AuditOutcome outcome, String reason) {
        RollingstonePrincipal principal = authentication instanceof RollingstoneAuthenticationToken token
                ? token.rollingstonePrincipal() : null;
        HttpServletRequest effective = request != null ? request : currentRequest();
        return new AuditEvent(UUID.randomUUID(), clock.instant(),
                principal == null ? null : principal.tenantKey(),
                principal == null ? null : principal.subject(),
                principal == null ? null : principal.clientId(),
                principal == null ? null : principal.actorType(),
                principal == null ? null : principal.deviceKeyThumbprint(),
                serviceName, eventType, action, resource, decision, policyVersion, outcome,
                effective == null ? null : effective.getRemoteAddr(),
                correlationId(effective),
                principal == null ? null : principal.authMethod(),
                null, null, null, reason);
    }

    public AuditEvent forCurrentCaller(String eventType, String action, String resource, AuthorizationDecision decision,
            AuditOutcome outcome, String reason) {
        return create(SecurityContextHolder.getContext().getAuthentication(), null, eventType, action, resource, decision,
                outcome, reason);
    }

    private static String correlationId(HttpServletRequest request) {
        if (request != null && request.getAttribute(CorrelationId.REQUEST_ATTRIBUTE) instanceof String value) {
            return value;
        }
        return CorrelationId.current().orElse(null);
    }

    private static HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes.getRequest() : null;
    }
}

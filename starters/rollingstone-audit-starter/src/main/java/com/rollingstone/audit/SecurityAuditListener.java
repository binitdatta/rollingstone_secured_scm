package com.rollingstone.audit;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

import com.rollingstone.audit.AuditEvent.AuditOutcome;
import com.rollingstone.audit.AuditEvent.AuthorizationDecision;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.SecurityOutcomeListener;

/**
 * Records authentication successes and failures and authorization denials. A failed authentication has no validated
 * tenant, so it goes to the unauthenticated partition; nothing from the rejected token is recorded.
 *
 * <p>Implements: FEDRAMP §10 "Coverage" (authentication, authorization); docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
public class SecurityAuditListener implements SecurityOutcomeListener {

    private final AuditRecorder recorder;
    private final AuditEventFactory events;

    public SecurityAuditListener(AuditRecorder recorder, AuditEventFactory events) {
        this.recorder = recorder;
        this.events = events;
    }

    @Override
    public void authenticationSucceeded(HttpServletRequest request, RollingstoneAuthenticationToken authentication) {
        recorder.recordIndependently(events.create(authentication, request, AuditEvent.AUTHENTICATION, "authenticate",
                resource(request), AuthorizationDecision.NOT_EVALUATED, AuditOutcome.SUCCESS, null));
    }

    @Override
    public void authenticationFailed(HttpServletRequest request, AuthenticationException exception) {
        recorder.recordIndependently(events.create(null, request, AuditEvent.AUTHENTICATION, "authenticate",
                resource(request), AuthorizationDecision.NOT_EVALUATED, AuditOutcome.FAILURE,
                exception.getClass().getSimpleName()));
    }

    @Override
    public void principalRefused(HttpServletRequest request, RollingstoneAuthenticationToken authentication,
            String reason) {
        recorder.recordIndependently(events.create(authentication, request, AuditEvent.AUTHENTICATION, "authenticate",
                resource(request), AuthorizationDecision.DENY, AuditOutcome.DENIED, reason));
    }

    @Override
    public void accessDenied(HttpServletRequest request, Authentication authentication, AccessDeniedException exception) {
        recorder.recordIndependently(events.create(authentication, request, AuditEvent.AUTHORIZATION, "authorize",
                resource(request), AuthorizationDecision.DENY, AuditOutcome.DENIED, exception.getClass().getSimpleName()));
    }

    /** Method and path only: query strings may carry data that does not belong in the audit trail. */
    private static String resource(HttpServletRequest request) {
        return request.getMethod() + " " + request.getRequestURI();
    }
}

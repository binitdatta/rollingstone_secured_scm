package com.rollingstone.audit;

import java.time.Instant;
import java.util.UUID;

import com.rollingstone.security.token.ActorType;

/**
 * One security-relevant event, with every field FEDRAMP §10 "Event schema" requires. AI components also fill model,
 * tool and AI action (FEDRAMP §18). Never carries tokens, passwords, secrets or unnecessary PII.
 *
 * <p>Implements: FEDRAMP §10 "Event schema", §18; WMS §15 "Audit"; docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
public record AuditEvent(
        UUID eventId,
        Instant timestamp,
        String tenant,
        String subject,
        String client,
        ActorType actorType,
        String device,
        String service,
        String eventType,
        String action,
        String resource,
        AuthorizationDecision authorizationDecision,
        String policyVersion,
        AuditOutcome outcome,
        String sourceIp,
        String correlationId,
        String authMethod,
        String model,
        String tool,
        String aiAction,
        String reason) {

    public static final String SCHEMA_VERSION = "1";

    /** Event types recorded automatically by the starter. Domain events use {@link #DOMAIN_ACTION}. */
    public static final String AUTHENTICATION = "authentication";
    public static final String AUTHORIZATION = "authorization";
    public static final String DOMAIN_ACTION = "domain-action";

    public enum AuditOutcome {
        SUCCESS, FAILURE, DENIED
    }

    public enum AuthorizationDecision {
        ALLOW, DENY, NOT_EVALUATED
    }
}

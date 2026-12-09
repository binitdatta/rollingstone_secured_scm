package com.rollingstone.audit.relay;

/**
 * Delivers one serialized audit event to the audit topic. Must not return until the broker has acknowledged it.
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport".
 */
public interface AuditEventPublisher {

    void publish(String key, String eventId, String payload) throws Exception;
}

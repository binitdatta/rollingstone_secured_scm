package com.rollingstone.messaging;

import java.time.Instant;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

/**
 * The WMS §17 event envelope: event ID, type, schema version, tenant, facility, aggregate ID and version, timestamp,
 * correlation and causation IDs, and the payload.
 *
 * <p>Implements: WMS §17 "Event envelope"; FEDRAMP §8 (tenant on every event).
 */
public record EventEnvelope(
        String eventId,
        String eventType,
        int schemaVersion,
        String tenant,
        String facility,
        String aggregateType,
        String aggregateId,
        long aggregateVersion,
        Instant occurredAt,
        String correlationId,
        String causationId,
        JsonNode payload) {

    /** Event types are PascalCase names (WMS §17), safe to use in a routing key. */
    public static final Pattern EVENT_TYPE = Pattern.compile("[A-Z][A-Za-z0-9]{1,63}");
}

package com.rollingstone.inventory.events;

import java.time.Instant;
import java.util.Map;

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
        Map<String, Object> payload) {

    public static final String INVENTORY_RECEIVED = "InventoryReceived";
    public static final String INVENTORY_ALLOCATED = "InventoryAllocated";
}

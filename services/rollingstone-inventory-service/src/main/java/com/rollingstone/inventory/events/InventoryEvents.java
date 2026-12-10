package com.rollingstone.inventory.events;

/**
 * The events the inventory context publishes (WMS §17; MAP row 8). They are written through the messaging starter's
 * outbox and relayed to {@code rollingstone.inventory.events} (ADR-0005).
 *
 * <p>Implements: WMS §17 "Inbound events", "Outbound events"; DEV-08.
 */
public final class InventoryEvents {

    public static final String INVENTORY_RECEIVED = "InventoryReceived";
    public static final String INVENTORY_ALLOCATED = "InventoryAllocated";

    private InventoryEvents() {
    }
}

package com.rollingstone.facility.domain;

/**
 * The fixed vocabularies of the facility model (WMS §04).
 *
 * <p>Implements: WMS §04 "Physical zones", "Location attributes".
 */
public final class FacilityTypes {

    private FacilityTypes() {
    }

    /** The WMS §04 physical zones. */
    public enum ZoneType {
        RECEIVING, QC, QUARANTINE, RESERVE, FORWARD_PICK, CROSS_DOCK, AUTOMATION, PACKING, STAGING, SHIPPING, RETURNS
    }

    public enum TemperatureClass {
        AMBIENT, CHILLED, FROZEN
    }

    /** Equipment that can reach a location (WMS §04 "equipment accessibility"). */
    public enum Equipment {
        MANUAL, PALLET_JACK, FORKLIFT, REACH_TRUCK, ORDER_PICKER, AMR, ASRS, CONVEYOR
    }

    /** Warehouses, buildings and zones. */
    public enum Status {
        ACTIVE, INACTIVE
    }

    /** Locations: blocked with a reason, and never deleted, only made inactive. */
    public enum LocationStatus {
        ACTIVE, BLOCKED, INACTIVE
    }
}

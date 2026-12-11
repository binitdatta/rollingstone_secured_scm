package com.rollingstone.policy;

import java.util.Objects;

/**
 * A resource's position in the scope model (ADR-0006 §2): the facility (warehouse) it belongs to, and, where it has
 * them, its zone and its inventory owner.
 *
 * @param facility the warehouse ID; required
 * @param zone the zone, or {@code null} for resources not in a zone (a warehouse, a building)
 * @param owner the inventory owner, or {@code null} for resources without one
 *
 * <p>Implements: ADR-0006 §2; WMS §15 "Scope model".
 */
public record ScopedResource(String facility, String zone, String owner) {

    public ScopedResource {
        Objects.requireNonNull(facility, "facility");
    }

    /** Marks a resource that spans every zone and owner of a facility: only a facility-wide grant covers it. */
    public static final String ENTIRE = "*";

    /** Something in the facility, outside any one zone or owner: any grant on the facility covers it (reads). */
    public static ScopedResource facility(String facility) {
        return new ScopedResource(facility, null, null);
    }

    /**
     * The facility as a whole, e.g. its configuration: covered only by a grant on the facility (or ALL) with no zone
     * and no owner. A supervisor of one zone can read the warehouse but not reconfigure it.
     */
    public static ScopedResource entireFacility(String facility) {
        return new ScopedResource(facility, ENTIRE, ENTIRE);
    }
}

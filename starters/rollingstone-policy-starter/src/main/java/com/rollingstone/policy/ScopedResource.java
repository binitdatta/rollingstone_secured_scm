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

    /**
     * Marks a resource that spans every zone and owner of a facility: only a facility-wide grant covers it. As the
     * facility, it marks tenant-wide data that only an {@code ALL} grant covers. No identifier can be {@code *}.
     */
    public static final String ENTIRE = "*";

    /**
     * Marks tenant-level reference data, which belongs to no facility (items, business partners): the facility
     * dimension does not narrow it, the owner does. No identifier can be {@code ~}.
     */
    public static final String NO_FACILITY = "~";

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

    /**
     * Reading tenant-level reference data: any grant covers it whatever its facility, so a supervisor of one warehouse
     * sees the items they handle; a grant limited to an owner covers only that owner's data.
     *
     * @param owner the owning inventory owner, or {@code null} for data without one
     */
    public static ScopedResource tenantLevel(String owner) {
        return new ScopedResource(NO_FACILITY, null, owner);
    }

    /**
     * Changing tenant-level reference data, which every warehouse uses: only a tenant-wide grant ({@code ALL}) covers
     * it, and a grant limited to an owner covers only that owner's data.
     *
     * @param owner the owning inventory owner, or {@link #ENTIRE} for data that only a grant without owner may change
     */
    public static ScopedResource tenantWide(String owner) {
        return new ScopedResource(ENTIRE, null, owner);
    }
}

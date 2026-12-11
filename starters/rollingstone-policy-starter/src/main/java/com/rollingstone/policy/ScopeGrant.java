package com.rollingstone.policy;

import java.util.regex.Pattern;

/**
 * One scope assignment (ADR-0006 §2, §4): a facility or {@code ALL}, optionally narrowed to one zone and one inventory
 * owner. {@code ALL} is the only way to grant tenant-wide access; no role implies it.
 *
 * <p>Implements: ADR-0006 §2, §4; WMS §15 "Scope model", §16.
 */
public record ScopeGrant(String facility, String zone, String owner) {

    /** Tenant-wide access on the facility dimension (ADR-0006 §4). */
    public static final String ALL = "ALL";

    /** Warehouse, zone and owner identifiers (WMS §19 request validation). */
    public static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    public ScopeGrant {
        if (facility == null || !(ALL.equals(facility) || IDENTIFIER.matcher(facility).matches())) {
            throw new IllegalArgumentException("A scope needs a facility ID or ALL");
        }
        if (zone != null && !IDENTIFIER.matcher(zone).matches()) {
            throw new IllegalArgumentException("Invalid zone");
        }
        if (owner != null && !IDENTIFIER.matcher(owner).matches()) {
            throw new IllegalArgumentException("Invalid owner");
        }
        if (ALL.equals(facility) && zone != null) {
            throw new IllegalArgumentException("A zone belongs to one facility; it cannot be combined with ALL");
        }
    }

    public static ScopeGrant facility(String facility) {
        return new ScopeGrant(facility, null, null);
    }

    /**
     * Whether this grant covers the resource. A grant without a zone or owner covers all of them. A resource without a
     * zone (a warehouse or building) is covered by any grant on its facility, so a zone-limited user still sees the
     * warehouse they work in; zone-level data is narrowed by the zone.
     */
    public boolean covers(ScopedResource resource) {
        boolean facilityMatches = ALL.equals(facility) || facility.equals(resource.facility())
                || ScopedResource.NO_FACILITY.equals(resource.facility());
        boolean zoneMatches = zone == null || resource.zone() == null
                || !ScopedResource.ENTIRE.equals(resource.zone()) && zone.equals(resource.zone());
        boolean ownerMatches = owner == null || resource.owner() == null
                || !ScopedResource.ENTIRE.equals(resource.owner()) && owner.equals(resource.owner());
        return facilityMatches && zoneMatches && ownerMatches;
    }
}

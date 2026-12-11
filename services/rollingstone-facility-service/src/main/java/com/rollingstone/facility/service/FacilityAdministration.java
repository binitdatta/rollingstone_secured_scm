package com.rollingstone.facility.service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.Audited;
import com.rollingstone.facility.domain.FacilityEvents;
import com.rollingstone.facility.domain.FacilityProblems;
import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.FacilityTypes.Status;
import com.rollingstone.facility.domain.FacilityTypes.ZoneType;
import com.rollingstone.facility.domain.Location;
import com.rollingstone.facility.domain.LocationGenerator;
import com.rollingstone.facility.domain.Warehouse;
import com.rollingstone.facility.domain.Warehouse.Building;
import com.rollingstone.facility.domain.Warehouse.Zone;
import com.rollingstone.facility.persistence.IdempotencyStore;
import com.rollingstone.facility.persistence.LocationStore;
import com.rollingstone.facility.persistence.WarehouseStore;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.policy.ScopedResource;
import com.rollingstone.security.fips.FipsDigests;
import com.rollingstone.tenant.TenantKey;

/**
 * The facility model of a tenant (WMS §04): warehouses with their buildings and zones, and locations. Every change:
 * <ul>
 * <li>is in the caller's tenant, from the validated token (DEV-03), and within their scope: zone-level checks here,
 * facility-level ones in {@code @PreAuthorize} (ADR-0006);</li>
 * <li>needs If-Match on an existing resource (WMS §19 "Concurrency");</li>
 * <li>publishes {@code WarehouseChanged} or {@code LocationChanged} through the outbox in the same transaction, and is
 * audited ({@code @Audited}): in that transaction, or as a FAILURE.</li>
 * </ul>
 * Locations are never deleted, only made inactive. Bulk generation is one transaction (AC9) behind an Idempotency-Key.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §6 AC5, AC9, AC12; WMS §04 "Hierarchy", "Location
 * attributes", "Physical zones"; WMS §17, §19; ADR-0006 §4.
 */
@Service
public class FacilityAdministration {

    static final String GENERATE = "location.generate";

    private final WarehouseStore warehouses;
    private final LocationStore locations;
    private final IdempotencyStore idempotency;
    private final DomainEvents events;
    private final PolicyChecks policy;
    private final JsonMapper json;
    private final Clock clock;

    public FacilityAdministration(WarehouseStore warehouses, LocationStore locations, IdempotencyStore idempotency,
            DomainEvents events, PolicyChecks policy, JsonMapper json, Clock clock) {
        this.warehouses = warehouses;
        this.locations = locations;
        this.idempotency = idempotency;
        this.events = events;
        this.policy = policy;
        this.json = json;
        this.clock = clock;
    }

    /** What a bulk generation did; the same for a repeated request with the same Idempotency-Key. */
    public record Generated(String warehouseId, String zoneCode, int count, String firstCode, String lastCode) {
    }

    /** The result, and whether it is the stored result of an earlier request with the same key. */
    public record Outcome(Generated generated, boolean repeated) {
    }

    // Warehouses, buildings and zones

    public List<Warehouse> warehouses(TenantKey tenant, ScopeFilter scope) {
        return warehouses.list(tenant, scope);
    }

    public Warehouse warehouse(TenantKey tenant, String warehouseId) {
        return warehouses.find(tenant, warehouseId).orElseThrow(FacilityProblems::notFound);
    }

    @Audited(action = "facility.warehouse.create", resource = "warehouse", resourceId = "#warehouseId")
    public Warehouse createWarehouse(TenantKey tenant, String warehouseId, String name, String timeZone, String by) {
        validTimeZone(timeZone);
        if (!warehouses.insert(tenant, warehouseId, name, timeZone, by, clock.instant())) {
            throw FacilityProblems.exists("A warehouse");
        }
        return publish(tenant, warehouse(tenant, warehouseId));
    }

    @Audited(action = "facility.warehouse.update", resource = "warehouse", resourceId = "#warehouseId")
    public Warehouse updateWarehouse(TenantKey tenant, String warehouseId, String ifMatch, String name, String timeZone,
            Status status, String by) {
        Warehouse current = current(tenant, warehouseId, ifMatch);
        validTimeZone(timeZone);
        advance(tenant, current, name, timeZone, status, by);
        return publish(tenant, warehouse(tenant, warehouseId));
    }

    @Audited(action = "facility.building.create", resource = "warehouse", resourceId = "#warehouseId + '/building/' + #building.code()")
    public Warehouse addBuilding(TenantKey tenant, String warehouseId, String ifMatch, Building building, String by) {
        Warehouse current = current(tenant, warehouseId, ifMatch);
        advance(tenant, current, current.name(), current.timeZone(), current.status(), by);
        if (!warehouses.insertBuilding(tenant, warehouseId, building)) {
            throw FacilityProblems.exists("A building");
        }
        return publish(tenant, warehouse(tenant, warehouseId));
    }

    @Audited(action = "facility.building.update", resource = "warehouse", resourceId = "#warehouseId + '/building/' + #building.code()")
    public Warehouse updateBuilding(TenantKey tenant, String warehouseId, String ifMatch, Building building, String by) {
        Warehouse current = current(tenant, warehouseId, ifMatch);
        current.building(building.code()).orElseThrow(FacilityProblems::notFound);
        advance(tenant, current, current.name(), current.timeZone(), current.status(), by);
        warehouses.updateBuilding(tenant, warehouseId, building);
        return publish(tenant, warehouse(tenant, warehouseId));
    }

    @Audited(action = "facility.zone.create", resource = "warehouse", resourceId = "#warehouseId + '/zone/' + #zone.code()")
    public Warehouse addZone(TenantKey tenant, String warehouseId, String ifMatch, Zone zone, String by) {
        Warehouse current = current(tenant, warehouseId, ifMatch);
        if (current.building(zone.buildingCode()).isEmpty()) {
            throw FacilityProblems.invalid("buildingCode names no building of this warehouse.");
        }
        advance(tenant, current, current.name(), current.timeZone(), current.status(), by);
        if (!warehouses.insertZone(tenant, warehouseId, zone)) {
            throw FacilityProblems.exists("A zone");
        }
        return publish(tenant, warehouse(tenant, warehouseId));
    }

    @Audited(action = "facility.zone.update", resource = "warehouse", resourceId = "#warehouseId + '/zone/' + #code")
    public Warehouse updateZone(TenantKey tenant, String warehouseId, String ifMatch, String code, ZoneType type,
            String name, Status status, String by) {
        Warehouse current = current(tenant, warehouseId, ifMatch);
        Zone existing = current.zone(code).orElseThrow(FacilityProblems::notFound);
        advance(tenant, current, current.name(), current.timeZone(), current.status(), by);
        warehouses.updateZone(tenant, warehouseId, new Zone(code, existing.buildingCode(), type, name, status));
        return publish(tenant, warehouse(tenant, warehouseId));
    }

    // Locations

    /** A location in the caller's scope, including its zone; otherwise 404 (ADR-0006 §4). */
    public Location location(TenantKey tenant, String warehouseId, String code) {
        Location location = locations.find(tenant, warehouseId, code).orElseThrow(FacilityProblems::notFound);
        requireZone(location.warehouseId(), location.zoneCode(), location.code(), "read");
        return location;
    }

    public List<Location> locations(TenantKey tenant, String warehouseId, String zone, LocationStatus status,
            String after, int limit, ScopeFilter scope) {
        return locations.list(tenant, warehouseId, zone, status, after, limit, scope);
    }

    @Audited(action = "facility.location.create", resource = "location", resourceId = "#warehouseId + '/' + #location.code()")
    public Location createLocation(TenantKey tenant, String warehouseId, Location location, String by) {
        requireZone(warehouseId, location.zoneCode(), location.code(), "configure");
        activeZone(tenant, warehouseId, location.zoneCode());
        try {
            locations.insertAll(tenant, List.of(location), by, clock.instant());
        }
        catch (DuplicateKeyException ex) {
            throw FacilityProblems.exists("A location");
        }
        return publish(tenant, locations.find(tenant, warehouseId, location.code()).orElseThrow());
    }

    /** New attributes, and ACTIVE or INACTIVE; blocking has its own operations, with a reason. */
    @Audited(action = "facility.location.update", resource = "location", resourceId = "#warehouseId + '/' + #code")
    public Location updateLocation(TenantKey tenant, String warehouseId, String code, String ifMatch,
            Location.Attributes attributes, LocationStatus status, String by) {
        Location current = currentLocation(tenant, warehouseId, code, ifMatch, "configure");
        if (status == LocationStatus.BLOCKED || current.status() == LocationStatus.BLOCKED && status != null) {
            throw FacilityProblems.conflict("Blocked locations are blocked and unblocked through block and unblock.");
        }
        LocationStatus next = status == null ? current.status() : status;
        Location changed = new Location(warehouseId, code, current.zoneCode(), current.aisle(), current.bay(),
                current.level(), attributes, next, next == current.status() ? current.statusReason() : null,
                current.version());
        return write(tenant, current, changed, by);
    }

    @Audited(action = "facility.location.block", resource = "location", resourceId = "#warehouseId + '/' + #code")
    public Location block(TenantKey tenant, String warehouseId, String code, String ifMatch, String reason, String by) {
        Location current = currentLocation(tenant, warehouseId, code, ifMatch, "block");
        if (current.status() != LocationStatus.ACTIVE) {
            throw FacilityProblems.conflict("Only an active location can be blocked.");
        }
        return write(tenant, current, current.with(LocationStatus.BLOCKED, reason, current.version()), by);
    }

    @Audited(action = "facility.location.unblock", resource = "location", resourceId = "#warehouseId + '/' + #code")
    public Location unblock(TenantKey tenant, String warehouseId, String code, String ifMatch, String reason, String by) {
        Location current = currentLocation(tenant, warehouseId, code, ifMatch, "block");
        if (current.status() != LocationStatus.BLOCKED) {
            throw FacilityProblems.conflict("Only a blocked location can be unblocked.");
        }
        return write(tenant, current, current.with(LocationStatus.ACTIVE, reason, current.version()), by);
    }

    /**
     * Generates aisles × bays × levels locations in one transaction: every location and its {@code LocationChanged}
     * event, or nothing (AC9). A code the warehouse already has fails the whole request (409). Repeating the request
     * with the same Idempotency-Key returns the first result and changes nothing.
     */
    @Audited(action = "facility.location.generate", resource = "location",
            resourceId = "#request.warehouseId() + '/' + #request.zoneCode() + '/*'")
    public Outcome generate(TenantKey tenant, String idempotencyKey, LocationGenerator.Request request, String by) {
        String hash = HexFormat.of().formatHex(FipsDigests.sha256(json.writeValueAsString(request)
                .getBytes(StandardCharsets.UTF_8)));
        requireZone(request.warehouseId(), request.zoneCode(), request.zoneCode() + "/*", "configure");
        Optional<IdempotencyStore.Stored> earlier = idempotency.find(tenant, idempotencyKey);
        if (earlier.isPresent()) {
            if (!earlier.get().operation().equals(GENERATE) || !earlier.get().requestHash().equals(hash)) {
                throw FacilityProblems.idempotencyKeyReused();
            }
            return new Outcome(json.readValue(earlier.get().response(), Generated.class), true);
        }
        activeZone(tenant, request.warehouseId(), request.zoneCode());
        List<Location> generated;
        try {
            generated = LocationGenerator.generate(request);
        }
        catch (IllegalArgumentException ex) {
            throw FacilityProblems.invalid(ex.getMessage());
        }
        Set<String> taken = locations.existingCodes(tenant, request.warehouseId(),
                generated.stream().map(Location::code).toList());
        if (!taken.isEmpty()) {
            throw FacilityProblems.conflict(taken.size() + " of the generated codes exist in this warehouse already, e.g. "
                    + taken.stream().sorted().findFirst().orElseThrow() + "; nothing was generated.");
        }
        Instant now = clock.instant();
        try {
            locations.insertAll(tenant, generated, by, now);
        }
        catch (DuplicateKeyException ex) {
            throw FacilityProblems.conflict("Some generated codes were created concurrently; nothing was generated.");
        }
        events.appendAll(tenant, FacilityEvents.LOCATION_CHANGED, FacilityEvents.LOCATION, null, generated.stream()
                .map(location -> new DomainEvents.Change(location.warehouseId(), location.aggregateId(),
                        location.version(), FacilityEvents.payload(location)))
                .toList());
        Generated result = new Generated(request.warehouseId(), request.zoneCode(), generated.size(),
                generated.getFirst().code(), generated.getLast().code());
        idempotency.save(tenant, idempotencyKey, GENERATE, hash, json.writeValueAsString(result), now);
        return new Outcome(result, false);
    }

    private Warehouse current(TenantKey tenant, String warehouseId, String ifMatch) {
        Warehouse current = warehouse(tenant, warehouseId);
        precondition(current.etag(), ifMatch);
        return current;
    }

    private void advance(TenantKey tenant, Warehouse current, String name, String timeZone, Status status, String by) {
        if (!warehouses.advance(tenant, current.warehouseId(), current.version(), name, timeZone, status, by,
                clock.instant())) {
            throw FacilityProblems.preconditionFailed();
        }
    }

    private Warehouse publish(TenantKey tenant, Warehouse warehouse) {
        events.append(tenant, FacilityEvents.WAREHOUSE_CHANGED, warehouse.warehouseId(), FacilityEvents.WAREHOUSE,
                warehouse.warehouseId(), warehouse.version(), null, FacilityEvents.payload(warehouse));
        return warehouse;
    }

    private Location currentLocation(TenantKey tenant, String warehouseId, String code, String ifMatch, String action) {
        Location current = locations.find(tenant, warehouseId, code).orElseThrow(FacilityProblems::notFound);
        requireZone(warehouseId, current.zoneCode(), code, action);
        precondition(current.etag(), ifMatch);
        return current;
    }

    private Location write(TenantKey tenant, Location current, Location changed, String by) {
        if (!locations.update(tenant, changed, current.version(), by, clock.instant())) {
            throw FacilityProblems.preconditionFailed();
        }
        return publish(tenant, locations.find(tenant, current.warehouseId(), current.code()).orElseThrow());
    }

    private Location publish(TenantKey tenant, Location location) {
        events.append(tenant, FacilityEvents.LOCATION_CHANGED, location.warehouseId(), FacilityEvents.LOCATION,
                location.aggregateId(), location.version(), null, FacilityEvents.payload(location));
        return location;
    }

    /** The caller's scope must reach the zone, not only the warehouse (ADR-0006 §4): 404 otherwise, audited. */
    private void requireZone(String warehouseId, String zoneCode, String resourceId, String action) {
        policy.requireInScope("location", warehouseId + "/" + resourceId, new ScopedResource(warehouseId, zoneCode, null),
                action);
    }

    private void activeZone(TenantKey tenant, String warehouseId, String zoneCode) {
        Zone zone = warehouse(tenant, warehouseId).zone(zoneCode)
                .orElseThrow(() -> FacilityProblems.invalid("zoneCode names no zone of this warehouse."));
        if (zone.status() != Status.ACTIVE) {
            throw FacilityProblems.conflict("The zone is inactive; no locations are added to it.");
        }
    }

    private static void precondition(String etag, String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw FacilityProblems.preconditionRequired();
        }
        if (!etag.equals(ifMatch.trim())) {
            throw FacilityProblems.preconditionFailed();
        }
    }

    private static void validTimeZone(String timeZone) {
        try {
            ZoneId.of(timeZone);
        }
        catch (RuntimeException ex) {
            throw FacilityProblems.invalid("timeZone is not an IANA time zone, e.g. America/Chicago.");
        }
    }
}

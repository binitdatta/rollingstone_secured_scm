package com.rollingstone.facility.api;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.facility.api.FacilityDtos.BuildingRequest;
import com.rollingstone.facility.api.FacilityDtos.CreateLocation;
import com.rollingstone.facility.api.FacilityDtos.CreateWarehouse;
import com.rollingstone.facility.api.FacilityDtos.GenerateLocations;
import com.rollingstone.facility.api.FacilityDtos.LocationPage;
import com.rollingstone.facility.api.FacilityDtos.LocationView;
import com.rollingstone.facility.api.FacilityDtos.Reason;
import com.rollingstone.facility.api.FacilityDtos.UpdateBuilding;
import com.rollingstone.facility.api.FacilityDtos.UpdateLocation;
import com.rollingstone.facility.api.FacilityDtos.UpdateWarehouse;
import com.rollingstone.facility.api.FacilityDtos.UpdateZone;
import com.rollingstone.facility.api.FacilityDtos.WarehouseSummary;
import com.rollingstone.facility.api.FacilityDtos.WarehouseView;
import com.rollingstone.facility.api.FacilityDtos.ZoneRequest;
import com.rollingstone.facility.domain.FacilityProblems;
import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.Location;
import com.rollingstone.facility.domain.LocationGenerator;
import com.rollingstone.facility.domain.Warehouse;
import com.rollingstone.facility.service.FacilityAdministration;
import com.rollingstone.facility.service.FacilityAdministration.Generated;
import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;

/**
 * The facility API, in the caller's own tenant (DEV-03). Authorization has two layers (ADR-0006 §4):
 * <ul>
 * <li>the role, here: a missing role is 403;</li>
 * <li>the facility and zone scope, from the service's projection of the access context: a warehouse or location
 * outside it is 404, as another tenant's is (ADR-0002), and lists are filtered in SQL.</li>
 * </ul>
 * Mutable resources carry an ETag and need If-Match (WMS §19). Buildings and zones change through their warehouse,
 * so they use the warehouse's ETag.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §6 AC5, AC9; WMS §04; WMS §19; ADR-0006.
 */
@RestController
@Validated
@RequestMapping("/v1/facility")
public class FacilityController {

    private static final String PERSON_IN_TENANT = "principal.tenantKey() != null"
            + " and principal.actorType() == T(com.rollingstone.security.token.ActorType).HUMAN";

    /** Reading the layout: any person of the tenant, as far as their scope reaches (the policy decides). */
    static final String READ = PERSON_IN_TENANT;

    /** Changing the layout: tenant administrators, within their scope. */
    static final String CONFIGURE = "hasRole('tenant-administrator') and " + PERSON_IN_TENANT;

    /** Blocking and unblocking a location: also the supervisors and inventory controllers who run the floor. */
    static final String BLOCK = "hasAnyRole('tenant-administrator', 'inventory-controller', 'inbound-supervisor',"
            + " 'outbound-supervisor') and " + PERSON_IN_TENANT;

    private static final String KEY = "[A-Za-z0-9._:-]{8,128}";
    private static final int MAX_PAGE = 500;

    private final FacilityAdministration administration;
    private final PolicyChecks policy;

    public FacilityController(FacilityAdministration administration, PolicyChecks policy) {
        this.administration = administration;
        this.policy = policy;
    }

    // Warehouses, buildings and zones

    @GetMapping("/warehouses")
    @PreAuthorize(READ)
    public List<WarehouseSummary> warehouses(@AuthenticationPrincipal RollingstonePrincipal principal) {
        return administration.warehouses(tenant(principal), policy.listFilter()).stream().map(WarehouseSummary::of)
                .toList();
    }

    @GetMapping("/warehouses/{warehouseId}")
    @PreAuthorize(READ + " and @policy.facility(#warehouseId)")
    public ResponseEntity<WarehouseView> warehouse(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId) {
        return view(administration.warehouse(tenant(principal), warehouseId), HttpStatus.OK);
    }

    /** Only someone whose scope covers the new warehouse as a whole, in practice ALL, can create it. */
    @PostMapping("/warehouses")
    @PreAuthorize(CONFIGURE + " and @policy.entireFacility(#body.warehouseId())")
    public ResponseEntity<WarehouseView> createWarehouse(@AuthenticationPrincipal RollingstonePrincipal principal,
            @Valid @RequestBody CreateWarehouse body) {
        return view(administration.createWarehouse(tenant(principal), body.warehouseId(), body.name(), body.timeZone(),
                principal.subject()), HttpStatus.CREATED);
    }

    @PutMapping("/warehouses/{warehouseId}")
    @PreAuthorize(CONFIGURE + " and @policy.entireFacility(#warehouseId)")
    public ResponseEntity<WarehouseView> updateWarehouse(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody UpdateWarehouse body) {
        return view(administration.updateWarehouse(tenant(principal), warehouseId, ifMatch, body.name(), body.timeZone(),
                body.status(), principal.subject()), HttpStatus.OK);
    }

    @PostMapping("/warehouses/{warehouseId}/buildings")
    @PreAuthorize(CONFIGURE + " and @policy.entireFacility(#warehouseId)")
    public ResponseEntity<WarehouseView> addBuilding(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody BuildingRequest body) {
        return view(administration.addBuilding(tenant(principal), warehouseId, ifMatch, body.building(),
                principal.subject()), HttpStatus.CREATED);
    }

    @PutMapping("/warehouses/{warehouseId}/buildings/{code}")
    @PreAuthorize(CONFIGURE + " and @policy.entireFacility(#warehouseId)")
    public ResponseEntity<WarehouseView> updateBuilding(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @PathVariable String code,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody UpdateBuilding body) {
        return view(administration.updateBuilding(tenant(principal), warehouseId, ifMatch,
                new Warehouse.Building(code, body.name(), body.status()), principal.subject()), HttpStatus.OK);
    }

    @PostMapping("/warehouses/{warehouseId}/zones")
    @PreAuthorize(CONFIGURE + " and @policy.entireFacility(#warehouseId)")
    public ResponseEntity<WarehouseView> addZone(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ZoneRequest body) {
        return view(administration.addZone(tenant(principal), warehouseId, ifMatch, body.zone(), principal.subject()),
                HttpStatus.CREATED);
    }

    @PutMapping("/warehouses/{warehouseId}/zones/{code}")
    @PreAuthorize(CONFIGURE + " and @policy.entireFacility(#warehouseId)")
    public ResponseEntity<WarehouseView> updateZone(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @PathVariable String code,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody UpdateZone body) {
        return view(administration.updateZone(tenant(principal), warehouseId, ifMatch, code, body.type(), body.name(),
                body.status(), principal.subject()), HttpStatus.OK);
    }

    // Locations: zone scope is checked in the service, once the location's zone is known

    @GetMapping("/warehouses/{warehouseId}/locations")
    @PreAuthorize(READ + " and @policy.facility(#warehouseId)")
    public LocationPage locations(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @RequestParam(required = false) String zone,
            @RequestParam(required = false) LocationStatus status, @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "100") int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw FacilityProblems.invalid("limit is 1-" + MAX_PAGE + ".");
        }
        List<Location> page = administration.locations(tenant(principal), warehouseId, zone, status, after, limit,
                policy.listFilter());
        return new LocationPage(page.stream().map(LocationView::of).toList(),
                page.size() == limit ? page.getLast().code() : null);
    }

    @GetMapping("/warehouses/{warehouseId}/locations/{code}")
    @PreAuthorize(READ + " and @policy.facility(#warehouseId)")
    public ResponseEntity<LocationView> location(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @PathVariable String code) {
        return view(administration.location(tenant(principal), warehouseId, code), HttpStatus.OK);
    }

    @PostMapping("/warehouses/{warehouseId}/locations")
    @PreAuthorize(CONFIGURE + " and @policy.facility(#warehouseId)")
    public ResponseEntity<LocationView> createLocation(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @Valid @RequestBody CreateLocation body) {
        FacilityDtos.AttributesBody attributes = body.attributes() == null ? FacilityDtos.AttributesBody.DEFAULT
                : body.attributes();
        Location location = new Location(warehouseId, body.code(), body.zoneCode(), body.aisle(), body.bay(),
                body.level(), attributes.attributes(), LocationStatus.ACTIVE, null, 1);
        return view(administration.createLocation(tenant(principal), warehouseId, location, principal.subject()),
                HttpStatus.CREATED);
    }

    @PutMapping("/warehouses/{warehouseId}/locations/{code}")
    @PreAuthorize(CONFIGURE + " and @policy.facility(#warehouseId)")
    public ResponseEntity<LocationView> updateLocation(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @PathVariable String code,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody UpdateLocation body) {
        return view(administration.updateLocation(tenant(principal), warehouseId, code, ifMatch,
                body.attributes().attributes(), body.status(), principal.subject()), HttpStatus.OK);
    }

    @PostMapping("/warehouses/{warehouseId}/locations/{code}/block")
    @PreAuthorize(BLOCK + " and @policy.facility(#warehouseId)")
    public ResponseEntity<LocationView> block(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @PathVariable String code,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody Reason body) {
        return view(administration.block(tenant(principal), warehouseId, code, ifMatch, body.reason(),
                principal.subject()), HttpStatus.OK);
    }

    @PostMapping("/warehouses/{warehouseId}/locations/{code}/unblock")
    @PreAuthorize(BLOCK + " and @policy.facility(#warehouseId)")
    public ResponseEntity<LocationView> unblock(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId, @PathVariable String code,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody Reason body) {
        return view(administration.unblock(tenant(principal), warehouseId, code, ifMatch, body.reason(),
                principal.subject()), HttpStatus.OK);
    }

    /**
     * Generates aisles × bays × levels locations in one zone, all or nothing (AC9). Needs an Idempotency-Key: the same
     * key and request return the first result again (200 instead of 201); the same key with another request is 422.
     */
    @PostMapping("/warehouses/{warehouseId}/locations/generate")
    @PreAuthorize(CONFIGURE + " and @policy.facility(#warehouseId)")
    public ResponseEntity<Generated> generate(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String warehouseId,
            @RequestHeader(name = "Idempotency-Key", required = false) @Pattern(regexp = KEY) String idempotencyKey,
            @Valid @RequestBody GenerateLocations body) {
        if (idempotencyKey == null) {
            throw FacilityProblems.idempotencyKeyRequired();
        }
        FacilityDtos.AttributesBody attributes = body.attributes() == null ? FacilityDtos.AttributesBody.DEFAULT
                : body.attributes();
        LocationGenerator.PickSequence sequence = body.pickSequence() == null ? null
                : new LocationGenerator.PickSequence(body.pickSequence().start(), body.pickSequence().step(),
                        body.pickSequence().serpentine());
        LocationGenerator.Request request = new LocationGenerator.Request(warehouseId, body.zoneCode(),
                body.codePattern(), body.aisles().axis(), body.bays().axis(), body.levels().axis(), sequence,
                attributes.attributes());
        FacilityAdministration.Outcome outcome = administration.generate(tenant(principal), idempotencyKey, request,
                principal.subject());
        return ResponseEntity.status(outcome.repeated() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore()).body(outcome.generated());
    }

    private static ResponseEntity<WarehouseView> view(Warehouse warehouse, HttpStatus status) {
        return ResponseEntity.status(status).eTag(warehouse.etag()).cacheControl(CacheControl.noStore())
                .body(WarehouseView.of(warehouse));
    }

    private static ResponseEntity<LocationView> view(Location location, HttpStatus status) {
        return ResponseEntity.status(status).eTag(location.etag()).cacheControl(CacheControl.noStore())
                .body(LocationView.of(location));
    }

    private static TenantKey tenant(RollingstonePrincipal principal) {
        return TenantKey.of(principal.tenantKey());
    }
}

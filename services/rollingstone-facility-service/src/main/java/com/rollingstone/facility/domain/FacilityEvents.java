package com.rollingstone.facility.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The facility context's events (Phase 3a D1; WMS §17 revision R6): full-state "changed" events keyed by aggregate ID,
 * so a consumer can rebuild its projection by replaying the stream.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §0 D1, §3.3 "Events"; WMS §17.
 */
public final class FacilityEvents {

    public static final String WAREHOUSE_CHANGED = "WarehouseChanged";
    public static final String LOCATION_CHANGED = "LocationChanged";
    public static final String WAREHOUSE = "Warehouse";
    public static final String LOCATION = "Location";

    private FacilityEvents() {
    }

    public static Map<String, Object> payload(Warehouse warehouse) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("warehouseId", warehouse.warehouseId());
        payload.put("name", warehouse.name());
        payload.put("timeZone", warehouse.timeZone());
        payload.put("status", warehouse.status().name());
        payload.put("buildings", warehouse.buildings().stream().map(building -> Map.of("code", building.code(),
                "name", building.name(), "status", building.status().name())).toList());
        payload.put("zones", warehouse.zones().stream().map(zone -> Map.of("code", zone.code(),
                "buildingCode", zone.buildingCode(), "type", zone.type().name(), "name", zone.name(),
                "status", zone.status().name())).toList());
        return payload;
    }

    public static Map<String, Object> payload(Location location) {
        Location.Attributes a = location.attributes();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("warehouseId", location.warehouseId());
        payload.put("code", location.code());
        payload.put("zoneCode", location.zoneCode());
        payload.put("aisle", location.aisle());
        payload.put("bay", location.bay());
        payload.put("level", location.level());
        payload.put("capacityUnits", a.capacityUnits());
        payload.put("lengthMm", a.lengthMm());
        payload.put("widthMm", a.widthMm());
        payload.put("heightMm", a.heightMm());
        payload.put("maxWeightG", a.maxWeightG());
        payload.put("temperatureClass", a.temperatureClass().name());
        payload.put("hazardClass", a.hazardClass());
        payload.put("pickSequence", a.pickSequence());
        payload.put("equipment", a.equipment().stream().map(Enum::name).sorted().toList());
        payload.put("status", location.status().name());
        payload.put("statusReason", location.statusReason());
        return payload;
    }
}

package com.rollingstone.facility.domain;

import java.util.List;
import java.util.Optional;

import com.rollingstone.facility.domain.FacilityTypes.Status;
import com.rollingstone.facility.domain.FacilityTypes.ZoneType;

/**
 * The Warehouse aggregate: a warehouse with its buildings and zones. Its version is the ETag of every change to any of
 * them, and the aggregate version of {@code WarehouseChanged} (WMS §17, §19).
 *
 * <p>Implements: WMS §04 "Hierarchy", "Physical zones"; WMS §19 "Concurrency".
 */
public record Warehouse(String warehouseId, String name, String timeZone, Status status, long version,
        List<Building> buildings, List<Zone> zones) {

    public Warehouse {
        buildings = List.copyOf(buildings);
        zones = List.copyOf(zones);
    }

    public record Building(String code, String name, Status status) {
    }

    public record Zone(String code, String buildingCode, ZoneType type, String name, Status status) {
    }

    public String etag() {
        return "\"v" + version + "\"";
    }

    public Optional<Building> building(String code) {
        return buildings.stream().filter(building -> building.code().equals(code)).findFirst();
    }

    public Optional<Zone> zone(String code) {
        return zones.stream().filter(zone -> zone.code().equals(code)).findFirst();
    }
}

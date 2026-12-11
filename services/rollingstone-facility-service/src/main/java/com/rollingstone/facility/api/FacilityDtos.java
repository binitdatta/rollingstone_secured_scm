package com.rollingstone.facility.api;

import java.util.List;
import java.util.Set;

import com.rollingstone.facility.domain.FacilityTypes.Equipment;
import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.FacilityTypes.Status;
import com.rollingstone.facility.domain.FacilityTypes.TemperatureClass;
import com.rollingstone.facility.domain.FacilityTypes.ZoneType;
import com.rollingstone.facility.domain.Location;
import com.rollingstone.facility.domain.LocationGenerator;
import com.rollingstone.facility.domain.Warehouse;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * Request and response bodies of the facility API. Identifiers are letters, digits, '.', '_', ':' and '-'.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3; WMS §04; WMS §19 "Request controls".
 */
public final class FacilityDtos {

    static final String ID = "[A-Za-z0-9._:-]{1,64}";
    static final String CODE = "[A-Za-z0-9._:-]{1,32}";

    private FacilityDtos() {
    }

    public record CreateWarehouse(@NotNull @Pattern(regexp = ID) String warehouseId, @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 64) String timeZone) {
    }

    public record UpdateWarehouse(@NotBlank @Size(max = 200) String name, @NotBlank @Size(max = 64) String timeZone,
            @NotNull Status status) {
    }

    public record BuildingRequest(@NotNull @Pattern(regexp = CODE) String code, @NotBlank @Size(max = 200) String name,
            Status status) {

        Warehouse.Building building() {
            return new Warehouse.Building(code, name, status == null ? Status.ACTIVE : status);
        }
    }

    public record UpdateBuilding(@NotBlank @Size(max = 200) String name, @NotNull Status status) {
    }

    public record ZoneRequest(@NotNull @Pattern(regexp = CODE) String code,
            @NotNull @Pattern(regexp = CODE) String buildingCode, @NotNull ZoneType type,
            @NotBlank @Size(max = 200) String name, Status status) {

        Warehouse.Zone zone() {
            return new Warehouse.Zone(code, buildingCode, type, name, status == null ? Status.ACTIVE : status);
        }
    }

    public record UpdateZone(@NotNull ZoneType type, @NotBlank @Size(max = 200) String name, @NotNull Status status) {
    }

    public record AttributesBody(@PositiveOrZero Integer capacityUnits, @PositiveOrZero Integer lengthMm,
            @PositiveOrZero Integer widthMm, @PositiveOrZero Integer heightMm, @PositiveOrZero Long maxWeightG,
            TemperatureClass temperatureClass, @Pattern(regexp = "[A-Za-z0-9.]{1,16}") String hazardClass,
            @PositiveOrZero Long pickSequence, @Size(max = 8) Set<Equipment> equipment) {

        static final AttributesBody DEFAULT = new AttributesBody(null, null, null, null, null, null, null, null, null);

        Location.Attributes attributes() {
            return new Location.Attributes(capacityUnits, lengthMm, widthMm, heightMm, maxWeightG, temperatureClass,
                    hazardClass, pickSequence, equipment);
        }

        static AttributesBody of(Location.Attributes a) {
            return new AttributesBody(a.capacityUnits(), a.lengthMm(), a.widthMm(), a.heightMm(), a.maxWeightG(),
                    a.temperatureClass(), a.hazardClass(), a.pickSequence(), a.equipment());
        }
    }

    public record CreateLocation(@NotNull @Pattern(regexp = ID) String code, @NotNull @Pattern(regexp = CODE) String zoneCode,
            @Pattern(regexp = "[A-Za-z0-9]{1,16}") String aisle, @Pattern(regexp = "[A-Za-z0-9]{1,16}") String bay,
            @Pattern(regexp = "[A-Za-z0-9]{1,16}") String level, @Valid AttributesBody attributes) {
    }

    /** Attributes, and optionally ACTIVE or INACTIVE (never deleted; BLOCKED only through block). */
    public record UpdateLocation(@NotNull @Valid AttributesBody attributes, LocationStatus status) {
    }

    public record Reason(@NotBlank @Size(max = 200) String reason) {
    }

    public record AxisBody(@PositiveOrZero Integer from, @PositiveOrZero Integer to, @PositiveOrZero @Max(8) Integer width,
            @Size(max = 1000) List<String> values) {

        LocationGenerator.Axis axis() {
            return new LocationGenerator.Axis(from, to, width, values);
        }
    }

    public record PickSequenceBody(@PositiveOrZero long start, long step, boolean serpentine) {
    }

    public record GenerateLocations(@NotNull @Pattern(regexp = CODE) String zoneCode,
            @NotBlank @Size(max = 64) String codePattern, @NotNull @Valid AxisBody aisles, @NotNull @Valid AxisBody bays,
            @NotNull @Valid AxisBody levels, PickSequenceBody pickSequence, @Valid AttributesBody attributes) {
    }

    public record WarehouseView(String warehouseId, String name, String timeZone, String status, long version,
            List<Warehouse.Building> buildings, List<Warehouse.Zone> zones) {

        static WarehouseView of(Warehouse w) {
            return new WarehouseView(w.warehouseId(), w.name(), w.timeZone(), w.status().name(), w.version(),
                    w.buildings(), w.zones());
        }
    }

    public record WarehouseSummary(String warehouseId, String name, String timeZone, String status) {

        static WarehouseSummary of(Warehouse w) {
            return new WarehouseSummary(w.warehouseId(), w.name(), w.timeZone(), w.status().name());
        }
    }

    public record LocationView(String warehouseId, String code, String zoneCode, String aisle, String bay, String level,
            AttributesBody attributes, String status, String statusReason, long version) {

        static LocationView of(Location l) {
            return new LocationView(l.warehouseId(), l.code(), l.zoneCode(), l.aisle(), l.bay(), l.level(),
                    AttributesBody.of(l.attributes()), l.status().name(), l.statusReason(), l.version());
        }
    }

    public record LocationPage(List<LocationView> locations, String next) {
    }
}

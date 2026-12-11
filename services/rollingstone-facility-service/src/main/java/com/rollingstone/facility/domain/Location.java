package com.rollingstone.facility.domain;

import java.util.Set;

import com.rollingstone.facility.domain.FacilityTypes.Equipment;
import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.FacilityTypes.TemperatureClass;

/**
 * A storage or handling location (WMS §04 "Location attributes"). Its aggregate ID in events is
 * {@code <warehouse>/<code>}; its version is the ETag of changes to it.
 *
 * <p>Implements: WMS §04 "Location attributes"; WMS §19 "Concurrency".
 */
public record Location(String warehouseId, String code, String zoneCode, String aisle, String bay, String level,
        Attributes attributes, LocationStatus status, String statusReason, long version) {

    /** What can be set on a location, alone or for every location of a bulk generation. */
    public record Attributes(Integer capacityUnits, Integer lengthMm, Integer widthMm, Integer heightMm,
            Long maxWeightG, TemperatureClass temperatureClass, String hazardClass, Long pickSequence,
            Set<Equipment> equipment) {

        public Attributes {
            temperatureClass = temperatureClass == null ? TemperatureClass.AMBIENT : temperatureClass;
            equipment = equipment == null || equipment.isEmpty() ? Set.of(Equipment.MANUAL) : Set.copyOf(equipment);
        }

        public Attributes withPickSequence(Long sequence) {
            return new Attributes(capacityUnits, lengthMm, widthMm, heightMm, maxWeightG, temperatureClass, hazardClass,
                    sequence, equipment);
        }
    }

    public String aggregateId() {
        return warehouseId + "/" + code;
    }

    public String etag() {
        return "\"v" + version + "\"";
    }

    public Location with(LocationStatus newStatus, String reason, long newVersion) {
        return new Location(warehouseId, code, zoneCode, aisle, bay, level, attributes, newStatus, reason, newVersion);
    }
}

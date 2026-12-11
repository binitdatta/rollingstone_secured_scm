package com.rollingstone.facility.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.facility.domain.FacilityTypes.Equipment;
import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.FacilityTypes.TemperatureClass;
import com.rollingstone.facility.domain.Location;
import com.rollingstone.facility.domain.Location.Attributes;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Locations, with optimistic concurrency on each location's version. Bulk inserts are JDBC batches in the caller's
 * transaction, so a generation is all or nothing (AC9). Every statement names the tenant (DEV-02 control 3); lists also
 * carry the caller's facility and zone scope (ADR-0006 §4).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §6 AC9; WMS §04 "Location attributes"; DEV-02.
 */
@Component
@TenantScopedSqlAccess(justification = "Facility persistence: JDBC with an explicit tenant on every statement")
public class LocationStore {

    private static final String COLUMNS = "warehouse_id, code, zone_code, aisle, bay, level, capacity_units, length_mm,"
            + " width_mm, height_mm, max_weight_g, temperature_class, hazard_class, pick_sequence, equipment, status,"
            + " status_reason, version";

    private final JdbcClient jdbc;
    private final NamedParameterJdbcTemplate batch;

    public LocationStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.batch = new NamedParameterJdbcTemplate(dataSource);
    }

    public Optional<Location> find(TenantKey tenant, String warehouseId, String code) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM location WHERE tenant_id = :tenant AND warehouse_id = :warehouse"
                + " AND code = :code")
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .param("code", code)
                .query(LocationStore::map)
                .optional();
    }

    /**
     * One page of a warehouse's locations in code order, within the caller's scope.
     *
     * @param zone only this zone, or null
     * @param after the last code of the previous page, or null
     */
    public List<Location> list(TenantKey tenant, String warehouseId, String zone, LocationStatus status, String after,
            int limit, ScopeFilter scope) {
        ScopeFilter.Predicate predicate = scope.predicate("warehouse_id", "zone_code", null);
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM location WHERE tenant_id = :tenant"
                + " AND warehouse_id = :warehouse AND " + predicate.sql());
        Map<String, Object> params = new java.util.LinkedHashMap<>(predicate.params());
        params.put("tenant", tenant.value());
        params.put("warehouse", warehouseId);
        if (zone != null) {
            sql.append(" AND zone_code = :zone");
            params.put("zone", zone);
        }
        if (status != null) {
            sql.append(" AND status = :status");
            params.put("status", status.name());
        }
        if (after != null) {
            sql.append(" AND code > :after");
            params.put("after", after);
        }
        sql.append(" ORDER BY code LIMIT :limit");
        params.put("limit", limit);
        return jdbc.sql(sql.toString()).params(params).query(LocationStore::map).list();
    }

    /** Which of these codes the warehouse already has. */
    public Set<String> existingCodes(TenantKey tenant, String warehouseId, Collection<String> codes) {
        Set<String> found = new java.util.HashSet<>();
        List<String> all = new ArrayList<>(codes);
        for (int from = 0; from < all.size(); from += 1000) {
            found.addAll(jdbc.sql("SELECT code FROM location WHERE tenant_id = :tenant AND warehouse_id = :warehouse"
                    + " AND code IN (:codes)")
                    .param("tenant", tenant.value())
                    .param("warehouse", warehouseId)
                    .param("codes", all.subList(from, Math.min(all.size(), from + 1000)))
                    .query(String.class)
                    .list());
        }
        return found;
    }

    /**
     * Inserts the locations at version 1 in batches, in the caller's transaction.
     *
     * @throws DuplicateKeyException if any code exists in the warehouse: the transaction then rolls back
     */
    public void insertAll(TenantKey tenant, List<Location> locations, String by, Instant now) {
        String sql = "INSERT INTO location (tenant_id, " + COLUMNS + ", created_at, updated_at, updated_by) VALUES"
                + " (:tenant, :warehouse, :code, :zone, :aisle, :bay, :level, :capacity, :length, :width, :height,"
                + " :weight, :temperature, :hazard, :sequence, :equipment, :status, :reason, 1, :now, :now, :by)";
        for (int from = 0; from < locations.size(); from += 1000) {
            SqlParameterSource[] rows = locations.subList(from, Math.min(locations.size(), from + 1000)).stream()
                    .map(location -> parameters(tenant, location, by, now)).toArray(SqlParameterSource[]::new);
            batch.batchUpdate(sql, rows);
        }
    }

    /**
     * Writes the location's attributes and status if its version is still {@code expectedVersion}.
     *
     * @return false if the version had moved on (412)
     */
    public boolean update(TenantKey tenant, Location location, long expectedVersion, String by, Instant now) {
        Attributes a = location.attributes();
        return jdbc.sql("UPDATE location SET capacity_units = :capacity, length_mm = :length, width_mm = :width,"
                + " height_mm = :height, max_weight_g = :weight, temperature_class = :temperature,"
                + " hazard_class = :hazard, pick_sequence = :sequence, equipment = :equipment, status = :status,"
                + " status_reason = :reason, version = version + 1, updated_at = :now, updated_by = :by"
                + " WHERE tenant_id = :tenant AND warehouse_id = :warehouse AND code = :code AND version = :expected")
                .param("capacity", a.capacityUnits())
                .param("length", a.lengthMm())
                .param("width", a.widthMm())
                .param("height", a.heightMm())
                .param("weight", a.maxWeightG())
                .param("temperature", a.temperatureClass().name())
                .param("hazard", a.hazardClass())
                .param("sequence", a.pickSequence())
                .param("equipment", equipment(a.equipment()))
                .param("status", location.status().name())
                .param("reason", location.statusReason())
                .param("now", Timestamp.from(now))
                .param("by", by)
                .param("tenant", tenant.value())
                .param("warehouse", location.warehouseId())
                .param("code", location.code())
                .param("expected", expectedVersion)
                .update() == 1;
    }

    private static MapSqlParameterSource parameters(TenantKey tenant, Location location, String by, Instant now) {
        Attributes a = location.attributes();
        return new MapSqlParameterSource()
                .addValue("tenant", tenant.value())
                .addValue("warehouse", location.warehouseId())
                .addValue("code", location.code())
                .addValue("zone", location.zoneCode())
                .addValue("aisle", location.aisle())
                .addValue("bay", location.bay())
                .addValue("level", location.level())
                .addValue("capacity", a.capacityUnits())
                .addValue("length", a.lengthMm())
                .addValue("width", a.widthMm())
                .addValue("height", a.heightMm())
                .addValue("weight", a.maxWeightG())
                .addValue("temperature", a.temperatureClass().name())
                .addValue("hazard", a.hazardClass())
                .addValue("sequence", a.pickSequence())
                .addValue("equipment", equipment(a.equipment()))
                .addValue("status", location.status().name())
                .addValue("reason", location.statusReason())
                .addValue("now", Timestamp.from(now))
                .addValue("by", by);
    }

    private static String equipment(Set<Equipment> equipment) {
        return equipment.stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    private static Location map(ResultSet row, int n) throws SQLException {
        EnumSet<Equipment> equipment = EnumSet.noneOf(Equipment.class);
        Arrays.stream(row.getString("equipment").split(",")).filter(value -> !value.isBlank())
                .map(Equipment::valueOf).forEach(equipment::add);
        Attributes attributes = new Attributes(integer(row, "capacity_units"), integer(row, "length_mm"),
                integer(row, "width_mm"), integer(row, "height_mm"), longValue(row, "max_weight_g"),
                TemperatureClass.valueOf(row.getString("temperature_class")), row.getString("hazard_class"),
                longValue(row, "pick_sequence"), equipment);
        return new Location(row.getString("warehouse_id"), row.getString("code"), row.getString("zone_code"),
                row.getString("aisle"), row.getString("bay"), row.getString("level"), attributes,
                LocationStatus.valueOf(row.getString("status")), row.getString("status_reason"), row.getLong("version"));
    }

    private static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static Long longValue(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }
}

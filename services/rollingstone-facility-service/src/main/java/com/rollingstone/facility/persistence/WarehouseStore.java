package com.rollingstone.facility.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.facility.domain.FacilityTypes.Status;
import com.rollingstone.facility.domain.FacilityTypes.ZoneType;
import com.rollingstone.facility.domain.Warehouse;
import com.rollingstone.facility.domain.Warehouse.Building;
import com.rollingstone.facility.domain.Warehouse.Zone;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * The Warehouse aggregate: warehouse, buildings and zones, with optimistic concurrency on the warehouse version. Every
 * statement names the tenant (DEV-02 control 3); lists also carry the caller's scope predicate (ADR-0006 §4).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3; WMS §04 "Hierarchy"; WMS §19 "Concurrency"; DEV-02.
 */
@Component
@TenantScopedSqlAccess(justification = "Facility persistence: JDBC with an explicit tenant on every statement")
public class WarehouseStore {

    private final JdbcClient jdbc;

    public WarehouseStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Warehouse> find(TenantKey tenant, String warehouseId) {
        return jdbc.sql("SELECT warehouse_id, name, time_zone, status, version FROM warehouse"
                + " WHERE tenant_id = :tenant AND warehouse_id = :warehouse")
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .query((row, n) -> new Warehouse(row.getString("warehouse_id"), row.getString("name"),
                        row.getString("time_zone"), Status.valueOf(row.getString("status")), row.getLong("version"),
                        buildings(tenant, warehouseId), zones(tenant, warehouseId)))
                .optional();
    }

    /** The warehouses the caller's scope reaches, without their buildings and zones. */
    public List<Warehouse> list(TenantKey tenant, ScopeFilter scope) {
        ScopeFilter.Predicate predicate = scope.predicate("warehouse_id", null, null);
        return jdbc.sql("SELECT warehouse_id, name, time_zone, status, version FROM warehouse WHERE tenant_id = :tenant"
                + " AND " + predicate.sql() + " ORDER BY warehouse_id")
                .param("tenant", tenant.value())
                .params(predicate.params())
                .query((row, n) -> new Warehouse(row.getString("warehouse_id"), row.getString("name"),
                        row.getString("time_zone"), Status.valueOf(row.getString("status")), row.getLong("version"),
                        List.of(), List.of()))
                .list();
    }

    /** @return false if a warehouse with this ID exists */
    public boolean insert(TenantKey tenant, String warehouseId, String name, String timeZone, String by, Instant now) {
        try {
            jdbc.sql("INSERT INTO warehouse (tenant_id, warehouse_id, name, time_zone, status, version, created_at,"
                    + " updated_at, updated_by) VALUES (:tenant, :warehouse, :name, :zone, 'ACTIVE', 1, :now, :now, :by)")
                    .param("tenant", tenant.value())
                    .param("warehouse", warehouseId)
                    .param("name", name)
                    .param("zone", timeZone)
                    .param("now", Timestamp.from(now))
                    .param("by", by)
                    .update();
            return true;
        }
        catch (DuplicateKeyException ex) {
            return false;
        }
    }

    /**
     * Moves the aggregate to the next version if it is still at {@code expectedVersion}, with the warehouse's own fields
     * (unchanged ones passed as they are). Every change to a building or zone calls this first.
     *
     * @return false if the version had moved on (412)
     */
    public boolean advance(TenantKey tenant, String warehouseId, long expectedVersion, String name, String timeZone,
            Status status, String by, Instant now) {
        return jdbc.sql("UPDATE warehouse SET name = :name, time_zone = :zone, status = :status, version = version + 1,"
                + " updated_at = :now, updated_by = :by"
                + " WHERE tenant_id = :tenant AND warehouse_id = :warehouse AND version = :expected")
                .param("name", name)
                .param("zone", timeZone)
                .param("status", status.name())
                .param("now", Timestamp.from(now))
                .param("by", by)
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .param("expected", expectedVersion)
                .update() == 1;
    }

    /** @return false if a building with this code exists in the warehouse */
    public boolean insertBuilding(TenantKey tenant, String warehouseId, Building building) {
        try {
            jdbc.sql("INSERT INTO building (tenant_id, warehouse_id, code, name, status)"
                    + " VALUES (:tenant, :warehouse, :code, :name, :status)")
                    .param("tenant", tenant.value())
                    .param("warehouse", warehouseId)
                    .param("code", building.code())
                    .param("name", building.name())
                    .param("status", building.status().name())
                    .update();
            return true;
        }
        catch (DuplicateKeyException ex) {
            return false;
        }
    }

    public void updateBuilding(TenantKey tenant, String warehouseId, Building building) {
        jdbc.sql("UPDATE building SET name = :name, status = :status"
                + " WHERE tenant_id = :tenant AND warehouse_id = :warehouse AND code = :code")
                .param("name", building.name())
                .param("status", building.status().name())
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .param("code", building.code())
                .update();
    }

    /** @return false if a zone with this code exists in the warehouse */
    public boolean insertZone(TenantKey tenant, String warehouseId, Zone zone) {
        try {
            jdbc.sql("INSERT INTO zone (tenant_id, warehouse_id, code, building_code, zone_type, name, status)"
                    + " VALUES (:tenant, :warehouse, :code, :building, :type, :name, :status)")
                    .param("tenant", tenant.value())
                    .param("warehouse", warehouseId)
                    .param("code", zone.code())
                    .param("building", zone.buildingCode())
                    .param("type", zone.type().name())
                    .param("name", zone.name())
                    .param("status", zone.status().name())
                    .update();
            return true;
        }
        catch (DuplicateKeyException ex) {
            return false;
        }
    }

    public void updateZone(TenantKey tenant, String warehouseId, Zone zone) {
        jdbc.sql("UPDATE zone SET zone_type = :type, name = :name, status = :status"
                + " WHERE tenant_id = :tenant AND warehouse_id = :warehouse AND code = :code")
                .param("type", zone.type().name())
                .param("name", zone.name())
                .param("status", zone.status().name())
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .param("code", zone.code())
                .update();
    }

    private List<Building> buildings(TenantKey tenant, String warehouseId) {
        return jdbc.sql("SELECT code, name, status FROM building WHERE tenant_id = :tenant AND warehouse_id = :warehouse"
                + " ORDER BY code")
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .query((row, n) -> new Building(row.getString("code"), row.getString("name"),
                        Status.valueOf(row.getString("status"))))
                .list();
    }

    private List<Zone> zones(TenantKey tenant, String warehouseId) {
        return jdbc.sql("SELECT code, building_code, zone_type, name, status FROM zone"
                + " WHERE tenant_id = :tenant AND warehouse_id = :warehouse ORDER BY code")
                .param("tenant", tenant.value())
                .param("warehouse", warehouseId)
                .query((row, n) -> new Zone(row.getString("code"), row.getString("building_code"),
                        ZoneType.valueOf(row.getString("zone_type")), row.getString("name"),
                        Status.valueOf(row.getString("status"))))
                .list();
    }
}

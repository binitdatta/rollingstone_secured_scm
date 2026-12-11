package com.rollingstone.facility;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import com.rollingstone.facility.domain.FacilityTypes.LocationStatus;
import com.rollingstone.facility.domain.FacilityTypes.Status;
import com.rollingstone.facility.domain.FacilityTypes.ZoneType;
import com.rollingstone.facility.domain.Location;
import com.rollingstone.facility.domain.Warehouse;
import com.rollingstone.facility.persistence.IdempotencyStore;
import com.rollingstone.facility.persistence.LocationStore;
import com.rollingstone.facility.persistence.WarehouseStore;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;

/**
 * DEV-02 control 5 for the facility service: a tenant-b administrator with tenant-wide scope in tenant-b cannot see or
 * change tenant-a's warehouses or locations through any endpoint (404, indistinguishable from missing; ADR-0002), the
 * same codes are independent in each tenant, and the stores never return or change another tenant's rows. The coverage
 * gate fails if an endpoint or SQL method has no test here.
 *
 * <p>Implements: DEV-02 control 5; DEV-03; ADR-0002; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC4.
 */
class CrossTenantIT extends FacilityITBase {

    static final TenantKey A = TenantKey.of("tenant-a");
    static final TenantKey B = TenantKey.of("tenant-b");

    @Autowired
    ApplicationContext context;

    @Autowired
    WarehouseStore warehouses;

    @Autowired
    LocationStore locations;

    @Autowired
    IdempotencyStore idempotency;

    @Test
    @CrossTenantTest(endpoints = { "GET /v1/facility/warehouses", "GET /v1/facility/warehouses/{warehouseId}",
            "GET /v1/facility/warehouses/{warehouseId}/locations",
            "GET /v1/facility/warehouses/{warehouseId}/locations/{code}" })
    void anotherTenantsLayoutIsNotFound() {
        String wh = newWarehouseId();
        warehouse(administrator("tenant-a", "ALL").token(), wh, "Z1");
        location(administrator("tenant-a", "ALL").token(), wh, "Z1", "L-1");
        String b = administrator("tenant-b", "ALL").token();
        assertThat(get("/v1/facility/warehouses/" + wh, b).statusCode()).isEqualTo(404);
        assertThat(get("/v1/facility/warehouses/" + wh + "/locations", b).statusCode()).isEqualTo(200);
        assertThat(json(get("/v1/facility/warehouses/" + wh + "/locations", b)).get("locations")).isEmpty();
        assertThat(get("/v1/facility/warehouses/" + wh + "/locations/L-1", b).statusCode()).isEqualTo(404);
        assertThat(json(get("/v1/facility/warehouses", b)).valueStream().map(w -> w.get("warehouseId").asString()))
                .doesNotContain(wh);
        // X-Tenant-ID is never a source of tenant context (FEDRAMP §8).
        assertThat(send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                "http://localhost:" + port + "/v1/facility/warehouses/" + wh)).header("Authorization", "Bearer " + b)
                .header("X-Tenant-ID", "tenant-a").GET().build()).statusCode()).isEqualTo(404);
    }

    @Test
    @CrossTenantTest(endpoints = { "POST /v1/facility/warehouses", "PUT /v1/facility/warehouses/{warehouseId}",
            "POST /v1/facility/warehouses/{warehouseId}/buildings",
            "PUT /v1/facility/warehouses/{warehouseId}/buildings/{code}",
            "POST /v1/facility/warehouses/{warehouseId}/zones",
            "PUT /v1/facility/warehouses/{warehouseId}/zones/{code}" })
    void anotherTenantsWarehouseCannotBeChangedAndItsCodesAreFree() {
        String wh = newWarehouseId();
        String a = administrator("tenant-a", "ALL").token();
        warehouse(a, wh, "Z1");
        String b = administrator("tenant-b", "ALL").token();
        String path = "/v1/facility/warehouses/" + wh;
        assertThat(put(path, b, Map.of("name", "Taken", "timeZone", "UTC", "status", "INACTIVE"), "If-Match", "\"v3\"")
                .statusCode()).isEqualTo(404);
        assertThat(post(path + "/buildings", b, Map.of("code", "B9", "name", "B9"), "If-Match", "\"v3\"").statusCode())
                .isEqualTo(404);
        assertThat(put(path + "/buildings/B1", b, Map.of("name", "Taken", "status", "INACTIVE"), "If-Match", "\"v3\"")
                .statusCode()).isEqualTo(404);
        assertThat(post(path + "/zones", b, Map.of("code", "Z9", "buildingCode", "B1", "type", "RESERVE", "name", "Z9"),
                "If-Match", "\"v3\"").statusCode()).isEqualTo(404);
        assertThat(put(path + "/zones/Z1", b, Map.of("type", "QUARANTINE", "name", "Taken", "status", "INACTIVE"),
                "If-Match", "\"v3\"").statusCode()).isEqualTo(404);
        assertThat(json(get(path, a)).get("version").asLong()).isEqualTo(3);
        assertThat(json(get(path, a)).get("name").asString()).startsWith("Synthetic");
        // Codes are unique per tenant: tenant-b can have a warehouse with the same ID.
        assertThat(post("/v1/facility/warehouses", b, Map.of("warehouseId", wh, "name", "Tenant B's own",
                "timeZone", "Europe/London")).statusCode()).isEqualTo(201);
        assertThat(json(get(path, a)).get("timeZone").asString()).isEqualTo("America/Chicago");
    }

    @Test
    @CrossTenantTest(endpoints = { "POST /v1/facility/warehouses/{warehouseId}/locations",
            "PUT /v1/facility/warehouses/{warehouseId}/locations/{code}",
            "POST /v1/facility/warehouses/{warehouseId}/locations/{code}/block",
            "POST /v1/facility/warehouses/{warehouseId}/locations/{code}/unblock",
            "POST /v1/facility/warehouses/{warehouseId}/locations/generate" })
    void anotherTenantsLocationsCannotBeChanged() {
        String wh = newWarehouseId();
        String a = administrator("tenant-a", "ALL").token();
        warehouse(a, wh, "Z1");
        location(a, wh, "Z1", "L-1");
        String b = administrator("tenant-b", "ALL").token();
        String path = "/v1/facility/warehouses/" + wh + "/locations";
        assertThat(post(path, b, Map.of("code", "L-2", "zoneCode", "Z1")).statusCode()).isIn(400, 404);
        assertThat(put(path + "/L-1", b, Map.of("attributes", Map.of(), "status", "INACTIVE"), "If-Match", "\"v1\"")
                .statusCode()).isEqualTo(404);
        assertThat(post(path + "/L-1/block", b, Map.of("reason", "Theirs"), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(404);
        assertThat(post(path + "/L-1/unblock", b, Map.of("reason", "Theirs"), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(404);
        assertThat(post(path + "/generate", b, Map.of("zoneCode", "Z1", "codePattern", "{aisle}{bay}{level}",
                "aisles", Map.of("from", 1, "to", 2), "bays", Map.of("from", 1, "to", 2), "levels", Map.of("from", 1, "to", 2)),
                "Idempotency-Key", "gen-" + UUID.randomUUID()).statusCode()).isIn(400, 404);
        assertThat(count("SELECT COUNT(*) FROM location WHERE warehouse_id = ?", wh)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM location WHERE warehouse_id = ? AND status = 'ACTIVE' AND version = 1", wh))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-b' AND aggregate_id LIKE ?", wh + "%"))
                .isZero();
    }

    @Test
    @CrossTenantTest(sqlAccess = { "WarehouseStore#find", "WarehouseStore#list", "WarehouseStore#insert",
            "WarehouseStore#advance", "WarehouseStore#insertBuilding", "WarehouseStore#updateBuilding",
            "WarehouseStore#insertZone", "WarehouseStore#updateZone" })
    void theWarehouseStoreKeepsTenantsApart() {
        String wh = newWarehouseId();
        Instant now = Instant.now();
        assertThat(warehouses.insert(A, wh, "A's", "UTC", "test", now)).isTrue();
        assertThat(warehouses.insertBuilding(A, wh, new Warehouse.Building("B1", "A's", Status.ACTIVE))).isTrue();
        assertThat(warehouses.insertZone(A, wh, new Warehouse.Zone("Z1", "B1", ZoneType.RESERVE, "A's", Status.ACTIVE)))
                .isTrue();

        assertThat(warehouses.find(B, wh)).isEmpty();
        assertThat(warehouses.list(B, ScopeFilter.unrestricted())).extracting(Warehouse::warehouseId).doesNotContain(wh);
        assertThat(warehouses.advance(B, wh, 1, "B's", "UTC", Status.INACTIVE, "test", now)).isFalse();
        warehouses.updateBuilding(B, wh, new Warehouse.Building("B1", "B's", Status.INACTIVE));
        warehouses.updateZone(B, wh, new Warehouse.Zone("Z1", "B1", ZoneType.QC, "B's", Status.INACTIVE));
        // The same ID in tenant-b is a different warehouse.
        assertThat(warehouses.insert(B, wh, "B's", "UTC", "test", now)).isTrue();

        Warehouse a = warehouses.find(A, wh).orElseThrow();
        assertThat(a.name()).isEqualTo("A's");
        assertThat(a.version()).isEqualTo(1);
        assertThat(a.buildings()).containsExactly(new Warehouse.Building("B1", "A's", Status.ACTIVE));
        assertThat(a.zones()).containsExactly(new Warehouse.Zone("Z1", "B1", ZoneType.RESERVE, "A's", Status.ACTIVE));
        assertThat(warehouses.find(B, wh).orElseThrow().buildings()).isEmpty();
        assertThat(warehouses.list(A, ScopeFilter.unrestricted())).extracting(Warehouse::warehouseId).contains(wh);
    }

    @Test
    @CrossTenantTest(sqlAccess = { "LocationStore#find", "LocationStore#list", "LocationStore#existingCodes",
            "LocationStore#insertAll", "LocationStore#update", "IdempotencyStore#find", "IdempotencyStore#save" })
    void theLocationAndIdempotencyStoresKeepTenantsApart() {
        String wh = newWarehouseId();
        Instant now = Instant.now();
        warehouses.insert(A, wh, "A's", "UTC", "test", now);
        warehouses.insertBuilding(A, wh, new Warehouse.Building("B1", "A's", Status.ACTIVE));
        warehouses.insertZone(A, wh, new Warehouse.Zone("Z1", "B1", ZoneType.RESERVE, "A's", Status.ACTIVE));
        Location location = new Location(wh, "L-1", "Z1", "01", "001", "A",
                new Location.Attributes(null, null, null, null, null, null, null, null, null), LocationStatus.ACTIVE,
                null, 1);
        locations.insertAll(A, List.of(location), "test", now);

        assertThat(locations.find(B, wh, "L-1")).isEmpty();
        assertThat(locations.list(B, wh, null, null, null, 100, ScopeFilter.unrestricted())).isEmpty();
        assertThat(locations.existingCodes(B, wh, Set.of("L-1"))).isEmpty();
        assertThat(locations.update(B, location.with(LocationStatus.INACTIVE, "B's", 1), 1, "test", now)).isFalse();
        assertThat(locations.find(A, wh, "L-1").orElseThrow().status()).isEqualTo(LocationStatus.ACTIVE);
        assertThat(locations.list(A, wh, null, null, null, 100, ScopeFilter.unrestricted())).hasSize(1);
        assertThat(locations.existingCodes(A, wh, Set.of("L-1", "L-2"))).containsExactly("L-1");

        String key = "key-" + UUID.randomUUID();
        idempotency.save(A, key, "location.generate", "0".repeat(64), "{}", now);
        assertThat(idempotency.find(B, key)).isEmpty();
        idempotency.save(B, key, "location.generate", "1".repeat(64), "{}", now);
        assertThat(idempotency.find(A, key).orElseThrow().requestHash()).isEqualTo("0".repeat(64));
    }

    @Test
    void everyEndpointAndSqlMethodHasACrossTenantTest() {
        CrossTenantCoverage.Report report = CrossTenantCoverage.analyze(context, "com.rollingstone.facility",
                "com.rollingstone.facility");
        assertThat(report.required()).contains("POST /v1/facility/warehouses/{warehouseId}/locations/generate",
                "sql LocationStore#insertAll");
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.facility", "com.rollingstone.facility");
    }
}

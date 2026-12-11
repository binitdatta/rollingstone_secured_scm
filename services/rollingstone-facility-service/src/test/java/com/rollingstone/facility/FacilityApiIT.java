package com.rollingstone.facility;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import com.rollingstone.policy.RollingstonePolicy;
import com.rollingstone.test.containers.AccessEvents;

/**
 * The facility API: the hierarchy with If-Match, locations, blocking with a reason, roles (403) and the facility and
 * zone scope (404, AC5), events and audit records (AC12).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §6 AC5, AC12; WMS §04, §19; ADR-0006 §4.
 */
class FacilityApiIT extends FacilityITBase {

    static final String POLICY_VERSION = "facility-v1+" + RollingstonePolicy.VERSION;

    @Test
    void theHierarchyIsBuiltWithIfMatchAndPublishedAsWarehouseChanged() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        HttpResponse<String> created = require(post("/v1/facility/warehouses", admin.token(), Map.of("warehouseId", wh,
                "name", "Synthetic DC", "timeZone", "America/Chicago")), 201);
        assertThat(etag(created)).isEqualTo("\"v1\"");
        assertThat(post("/v1/facility/warehouses", admin.token(), Map.of("warehouseId", wh, "name", "Again",
                "timeZone", "America/Chicago")).statusCode()).isEqualTo(409);
        assertThat(post("/v1/facility/warehouses", admin.token(), Map.of("warehouseId", newWarehouseId(), "name", "X",
                "timeZone", "Mars/Olympus")).statusCode()).isEqualTo(400);

        String path = "/v1/facility/warehouses/" + wh;
        Map<String, String> building = Map.of("code", "B1", "name", "Building 1");
        assertThat(post(path + "/buildings", admin.token(), building).statusCode()).isEqualTo(428);
        HttpResponse<String> withBuilding = require(post(path + "/buildings", admin.token(), building, "If-Match",
                "\"v1\""), 201);
        assertThat(post(path + "/buildings", admin.token(), Map.of("code", "B2", "name", "Stale"), "If-Match", "\"v1\"")
                .statusCode()).isEqualTo(412);
        HttpResponse<String> withZone = require(post(path + "/zones", admin.token(), Map.of("code", "PICK-A",
                "buildingCode", "B1", "type", "FORWARD_PICK", "name", "Pick A"), "If-Match", etag(withBuilding)), 201);
        assertThat(post(path + "/zones", admin.token(), Map.of("code", "Z9", "buildingCode", "NOPE", "type", "RESERVE",
                "name", "Nowhere"), "If-Match", etag(withZone)).statusCode()).isEqualTo(400);
        assertThat(post(path + "/zones", admin.token(), Map.of("code", "Z9", "buildingCode", "B1", "type", "ATTIC",
                "name", "Not a zone type"), "If-Match", etag(withZone)).statusCode()).isEqualTo(400);

        JsonNode view = json(require(get(path, admin.token()), 200));
        assertThat(view.get("version").asLong()).isEqualTo(3);
        assertThat(view.get("buildings").get(0).get("code").asString()).isEqualTo("B1");
        assertThat(view.get("zones").get(0).get("type").asString()).isEqualTo("FORWARD_PICK");

        HttpResponse<String> renamed = require(put(path, admin.token(), Map.of("name", "Renamed DC",
                "timeZone", "America/New_York", "status", "ACTIVE"), "If-Match", "\"v3\""), 200);
        assertThat(etag(renamed)).isEqualTo("\"v4\"");
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'WarehouseChanged'"
                + " AND aggregate_id = ?", wh)).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND aggregate_id = ?"
                + " AND envelope->>'$.aggregateVersion' = '4' AND envelope->>'$.payload.name' = 'Renamed DC'"
                + " AND envelope->>'$.facility' = ?", wh, wh)).isEqualTo(1);
    }

    @Test
    void everyChangeIsAuditedWithTheSubjectPolicyVersionAndOutcome() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        warehouse(admin.token(), wh, "Z1");
        location(admin.token(), wh, "Z1", "Z1-01");
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a'"
                + " AND payload->>'$.subject' = ? AND payload->>'$.outcome' = 'SUCCESS'"
                + " AND payload->>'$.authorizationDecision' = 'ALLOW' AND payload->>'$.policyVersion' = ?"
                + " AND payload->>'$.action' IN ('facility.warehouse.create', 'facility.building.create',"
                + " 'facility.zone.create', 'facility.location.create')", admin.subject(), POLICY_VERSION))
                .isEqualTo(4);
        // A refused change is audited too, as a FAILURE (412).
        assertThat(put("/v1/facility/warehouses/" + wh, admin.token(), Map.of("name", "X", "timeZone", "UTC",
                "status", "ACTIVE"), "If-Match", "\"v1\"").statusCode()).isEqualTo(412);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.action' = 'facility.warehouse.update' AND payload->>'$.outcome' = 'FAILURE'",
                admin.subject())).isEqualTo(1);
    }

    @Test
    void aSupervisorScopedToOneWarehouseSeesNothingOfAnother() { // AC5
        Person admin = administrator("tenant-a", "ALL");
        String wh1 = newWarehouseId();
        String wh2 = newWarehouseId();
        warehouse(admin.token(), wh1, "Z1");
        warehouse(admin.token(), wh2, "Z1");
        location(admin.token(), wh1, "Z1", "L-1");
        location(admin.token(), wh2, "Z1", "L-1");
        Person supervisor = person("tenant-a", List.of(AccessEvents.Grant.facility(wh1)), "inbound-supervisor");

        assertThat(get("/v1/facility/warehouses/" + wh1, supervisor.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/facility/warehouses/" + wh1 + "/locations/L-1", supervisor.token()).statusCode())
                .isEqualTo(200);
        assertThat(get("/v1/facility/warehouses/" + wh2, supervisor.token()).statusCode()).isEqualTo(404);
        assertThat(get("/v1/facility/warehouses/" + wh2 + "/locations/L-1", supervisor.token()).statusCode())
                .isEqualTo(404);
        assertThat(get("/v1/facility/warehouses/" + wh2 + "/locations", supervisor.token()).statusCode())
                .isEqualTo(404);
        // Out of scope looks exactly like missing, even to someone who may see everything (only the path differs).
        JsonNode outOfScope = json(get("/v1/facility/warehouses/" + wh2, supervisor.token()));
        JsonNode missing = json(get("/v1/facility/warehouses/WH-MISSING", admin.token()));
        for (String field : List.of("status", "title", "detail")) {
            assertThat(outOfScope.get(field)).as(field).isEqualTo(missing.get(field));
        }
        assertThat(json(get("/v1/facility/warehouses", supervisor.token())).valueStream()
                .map(w -> w.get("warehouseId").asString())).containsExactly(wh1);
        assertThat(json(get("/v1/facility/warehouses", admin.token())).valueStream()
                .map(w -> w.get("warehouseId").asString())).contains(wh1, wh2);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.authorizationDecision' = 'DENY' AND payload->>'$.resource' LIKE ?",
                supervisor.subject(), "%" + wh2 + "%")).isGreaterThanOrEqualTo(3);
    }

    @Test
    void aZoneScopeReachesItsZoneOnlyAndNeverTheWarehouseConfiguration() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        String etag = warehouse(admin.token(), wh, "Z1", "Z2");
        String z1 = location(admin.token(), wh, "Z1", "Z1-01");
        location(admin.token(), wh, "Z2", "Z2-01");
        Person supervisor = person("tenant-a", List.of(zone(wh, "Z1")), "inbound-supervisor", ADMIN_ROLE);
        String path = "/v1/facility/warehouses/" + wh;

        assertThat(get(path, supervisor.token()).statusCode()).as("the warehouse itself").isEqualTo(200);
        assertThat(get(path + "/locations/Z2-01", supervisor.token()).statusCode()).isEqualTo(404);
        assertThat(json(get(path + "/locations", supervisor.token())).get("locations").valueStream()
                .map(l -> l.get("code").asString())).containsExactly("Z1-01");
        // Configuring the warehouse needs a grant on the whole facility; administering a zone does not.
        assertThat(put(path, supervisor.token(), Map.of("name", "Mine now", "timeZone", "UTC", "status", "ACTIVE"),
                "If-Match", etag).statusCode()).isEqualTo(404);
        assertThat(post(path + "/zones", supervisor.token(), Map.of("code", "Z3", "buildingCode", "B1",
                "type", "RESERVE", "name", "Z3"), "If-Match", etag).statusCode()).isEqualTo(404);
        assertThat(post(path + "/locations", supervisor.token(), Map.of("code", "Z2-02", "zoneCode", "Z2"))
                .statusCode()).isEqualTo(404);
        assertThat(post(path + "/locations/Z1-01/block", supervisor.token(), Map.of("reason", "Spill"), "If-Match", z1)
                .statusCode()).isEqualTo(200);
        assertThat(post(path + "/locations/Z2-01/block", supervisor.token(), Map.of("reason", "Spill"), "If-Match",
                "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(count("SELECT COUNT(*) FROM location WHERE tenant_id = 'tenant-a' AND warehouse_id = ?"
                + " AND status = 'BLOCKED'", wh)).isEqualTo(1);
    }

    @Test
    void locationsAreBlockedWithAReasonAndNeverDeleted() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        warehouse(admin.token(), wh, "Z1");
        String etag = location(admin.token(), wh, "Z1", "L-1");
        String path = "/v1/facility/warehouses/" + wh + "/locations/L-1";
        Person controller = person("tenant-a", List.of(AccessEvents.Grant.facility(wh)), "inventory-controller");

        assertThat(post(path + "/block", controller.token(), Map.of("reason", "Damaged upright")).statusCode())
                .isEqualTo(428);
        assertThat(post(path + "/block", controller.token(), Map.of("reason", " "), "If-Match", etag).statusCode())
                .isEqualTo(400);
        HttpResponse<String> blocked = require(post(path + "/block", controller.token(),
                Map.of("reason", "Damaged upright"), "If-Match", etag), 200);
        assertThat(json(blocked).get("status").asString()).isEqualTo("BLOCKED");
        assertThat(json(blocked).get("statusReason").asString()).isEqualTo("Damaged upright");
        assertThat(post(path + "/block", controller.token(), Map.of("reason", "Again"), "If-Match", etag(blocked))
                .statusCode()).isEqualTo(409);
        // Blocking is not an attribute update.
        assertThat(put(path, admin.token(), Map.of("attributes", Map.of(), "status", "ACTIVE"), "If-Match",
                etag(blocked)).statusCode()).isEqualTo(409);
        HttpResponse<String> unblocked = require(post(path + "/unblock", controller.token(),
                Map.of("reason", "Upright replaced"), "If-Match", etag(blocked)), 200);
        assertThat(json(unblocked).get("status").asString()).isEqualTo("ACTIVE");

        HttpResponse<String> inactive = require(put(path, admin.token(), Map.of("attributes", Map.of("capacityUnits", 40,
                "temperatureClass", "CHILLED", "equipment", List.of("FORKLIFT", "REACH_TRUCK")), "status", "INACTIVE"),
                "If-Match", etag(unblocked)), 200);
        assertThat(json(inactive).get("status").asString()).isEqualTo("INACTIVE");
        assertThat(json(inactive).get("attributes").get("temperatureClass").asString()).isEqualTo("CHILLED");
        assertThat(json(inactive).get("version").asLong()).isEqualTo(4);
        assertThat(send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + admin.token()).DELETE().build()).statusCode()).isEqualTo(405);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'LocationChanged'"
                + " AND aggregate_id = ?", wh + "/L-1")).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.action' IN ('facility.location.block', 'facility.location.unblock')"
                + " AND payload->>'$.outcome' = 'SUCCESS'", controller.subject())).isEqualTo(2);
    }

    @Test
    void rolesDecideWhatInScopeCallersMayDo() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        String etag = warehouse(admin.token(), wh, "Z1");
        String location = location(admin.token(), wh, "Z1", "L-1");
        String path = "/v1/facility/warehouses/" + wh;
        Person picker = person("tenant-a", List.of(AccessEvents.Grant.facility("ALL")), "picker");

        assertThat(get(path + "/locations/L-1", picker.token()).statusCode()).isEqualTo(200);
        assertThat(post(path + "/locations", picker.token(), Map.of("code", "L-2", "zoneCode", "Z1")).statusCode())
                .isEqualTo(403);
        assertThat(put(path, picker.token(), Map.of("name", "X", "timeZone", "UTC", "status", "ACTIVE"), "If-Match", etag)
                .statusCode()).isEqualTo(403);
        assertThat(post(path + "/locations/L-1/block", picker.token(), Map.of("reason", "Mine"), "If-Match", location)
                .statusCode()).isEqualTo(403);
        // Roles never imply scope: an administrator with no scope record sees nothing.
        String unscoped = REALMS.human("tenant-a", UUID.randomUUID().toString(), AUDIENCE, ADMIN_ROLE);
        assertThat(get(path, unscoped).statusCode()).isEqualTo(404);
        assertThat(json(get("/v1/facility/warehouses", unscoped))).isEmpty();
    }

    @Test
    void onlyPeopleOfATrustedTenantRealmGetIn() {
        String wh = newWarehouseId();
        warehouse(administrator("tenant-a", "ALL").token(), wh, "Z1");
        String path = "/v1/facility/warehouses/" + wh;
        assertThat(get(path, null).statusCode()).isEqualTo(401);
        // AC3: a platform token has no tenant and its issuer is not a tenant realm.
        String platform = REALMS.token("platform", AUDIENCE, claims -> claims.claim("tenant", null)
                .claim("actor_type", "human").claim("realm_access", Map.of("roles", List.of(ADMIN_ROLE))));
        assertThat(get(path, platform).statusCode()).isEqualTo(401);
        // A workload has no business with the layout API yet: services read facility events.
        String workload = REALMS.token("tenant-a", AUDIENCE, claims -> claims.claim("realm_access",
                Map.of("roles", List.of(ADMIN_ROLE))));
        assertThat(get(path, workload).statusCode()).isEqualTo(403);
        assertThat(get(path, REALMS.human("tenant-a", UUID.randomUUID().toString(), "rollingstone-access-service",
                ADMIN_ROLE)).statusCode()).isEqualTo(401);
    }
}

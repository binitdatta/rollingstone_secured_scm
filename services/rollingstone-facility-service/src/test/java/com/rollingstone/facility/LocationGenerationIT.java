package com.rollingstone.facility;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/**
 * Bulk location generation (AC9): 10,000 locations in one request, all or nothing, codes unique per warehouse, behind
 * an Idempotency-Key.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §6 AC9; WMS §04 "Location attributes"; WMS §19.
 */
class LocationGenerationIT extends FacilityITBase {

    /** 20 aisles × 50 bays × 10 levels. */
    static Map<String, Object> tenThousand(String zone) {
        return Map.of("zoneCode", zone, "codePattern", "{zone}-{aisle}-{bay}-{level}",
                "aisles", Map.of("from", 1, "to", 20, "width", 2),
                "bays", Map.of("from", 1, "to", 50, "width", 3),
                "levels", Map.of("values", List.of("A", "B", "C", "D", "E", "F", "G", "H", "J", "K")),
                "pickSequence", Map.of("start", 10, "step", 10, "serpentine", true),
                "attributes", Map.of("capacityUnits", 48, "maxWeightG", 1_000_000, "equipment", List.of("MANUAL")));
    }

    @Test
    void tenThousandLocationsAreGeneratedAtomicallyAndOnlyOnce() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        warehouse(admin.token(), wh, "RSV");
        String path = "/v1/facility/warehouses/" + wh + "/locations/generate";
        String key = "gen-" + UUID.randomUUID();

        Instant start = Instant.now();
        HttpResponse<String> generated = require(post(path, admin.token(), tenThousand("RSV"), "Idempotency-Key", key), 201);
        Duration took = Duration.between(start, Instant.now());
        System.out.println("AC9: 10,000 locations and their events generated in " + took.toMillis() + " ms");
        JsonNode result = json(generated);
        assertThat(result.get("count").asInt()).isEqualTo(10_000);
        assertThat(result.get("firstCode").asString()).isEqualTo("RSV-01-001-A");
        assertThat(result.get("lastCode").asString()).isEqualTo("RSV-20-001-K"); // aisle 20 walks the bays backwards
        assertThat(count("SELECT COUNT(*) FROM location WHERE tenant_id = 'tenant-a' AND warehouse_id = ?", wh))
                .isEqualTo(10_000);
        assertThat(count("SELECT COUNT(DISTINCT pick_sequence) FROM location WHERE tenant_id = 'tenant-a'"
                + " AND warehouse_id = ?", wh)).isEqualTo(10_000);
        assertThat(count("SELECT pick_sequence FROM location WHERE tenant_id = 'tenant-a' AND warehouse_id = ?"
                + " AND code = 'RSV-02-050-A'", wh)).as("serpentine: aisle 2 starts at bay 50").isEqualTo(5010);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'LocationChanged'"
                + " AND aggregate_id LIKE ?", wh + "/%")).isEqualTo(10_000);

        // The same key and request: the first result again, and nothing new.
        HttpResponse<String> again = require(post(path, admin.token(), tenThousand("RSV"), "Idempotency-Key", key), 200);
        assertThat(json(again)).isEqualTo(result);
        assertThat(count("SELECT COUNT(*) FROM location WHERE tenant_id = 'tenant-a' AND warehouse_id = ?", wh))
                .isEqualTo(10_000);
        // The same key with another request is refused.
        Map<String, Object> other = Map.of("zoneCode", "RSV", "codePattern", "X{aisle}{bay}{level}",
                "aisles", Map.of("from", 1, "to", 1), "bays", Map.of("from", 1, "to", 1), "levels", Map.of("from", 1, "to", 1));
        assertThat(post(path, admin.token(), other, "Idempotency-Key", key).statusCode()).isEqualTo(422);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.action' = 'facility.location.generate' AND payload->>'$.outcome' = 'SUCCESS'",
                admin.subject())).isEqualTo(2);
    }

    @Test
    void anOverlapGeneratesNothing() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        warehouse(admin.token(), wh, "PICK");
        location(admin.token(), wh, "PICK", "PICK-03-42");
        Map<String, Object> request = Map.of("zoneCode", "PICK", "codePattern", "{zone}-{aisle}-{bay}{level}",
                "aisles", Map.of("from", 1, "to", 5, "width", 2), "bays", Map.of("from", 1, "to", 9),
                "levels", Map.of("values", List.of("", "2")));
        assertThat(post("/v1/facility/warehouses/" + wh + "/locations/generate", admin.token(), request,
                "Idempotency-Key", "gen-" + UUID.randomUUID()).statusCode()).as("an empty level value").isEqualTo(400);
        Map<String, Object> overlapping = Map.of("zoneCode", "PICK", "codePattern", "{zone}-{aisle}-{bay}{level}",
                "aisles", Map.of("from", 1, "to", 5, "width", 2), "bays", Map.of("from", 1, "to", 9),
                "levels", Map.of("values", List.of("2", "3")));
        HttpResponse<String> refused = post("/v1/facility/warehouses/" + wh + "/locations/generate", admin.token(),
                overlapping, "Idempotency-Key", "gen-" + UUID.randomUUID());
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.body()).contains("PICK-03-42");
        assertThat(count("SELECT COUNT(*) FROM location WHERE tenant_id = 'tenant-a' AND warehouse_id = ?", wh))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'LocationChanged'"
                + " AND aggregate_id LIKE ?", wh + "/%")).isEqualTo(1);
    }

    @Test
    void requestsAreValidatedBeforeAnythingIsWritten() {
        Person admin = administrator("tenant-a", "ALL");
        String wh = newWarehouseId();
        warehouse(admin.token(), wh, "RSV");
        String path = "/v1/facility/warehouses/" + wh + "/locations/generate";
        assertThat(post(path, admin.token(), tenThousand("RSV")).statusCode()).as("no Idempotency-Key").isEqualTo(400);
        Map<String, Object> tooMany = Map.of("zoneCode", "RSV", "codePattern", "{aisle}{bay}{level}",
                "aisles", Map.of("from", 1, "to", 100), "bays", Map.of("from", 1, "to", 100),
                "levels", Map.of("from", 1, "to", 3));
        assertThat(post(path, admin.token(), tooMany, "Idempotency-Key", "gen-" + UUID.randomUUID()).statusCode())
                .isEqualTo(400);
        Map<String, Object> noLevel = Map.of("zoneCode", "RSV", "codePattern", "{aisle}-{bay}",
                "aisles", Map.of("from", 1, "to", 2), "bays", Map.of("from", 1, "to", 2), "levels", Map.of("from", 1, "to", 2));
        assertThat(post(path, admin.token(), noLevel, "Idempotency-Key", "gen-" + UUID.randomUUID()).statusCode())
                .isEqualTo(400);
        assertThat(post(path, admin.token(), tenThousand("NOZONE"), "Idempotency-Key", "gen-" + UUID.randomUUID())
                .statusCode()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) FROM location WHERE tenant_id = 'tenant-a' AND warehouse_id = ?", wh)).isZero();
    }
}

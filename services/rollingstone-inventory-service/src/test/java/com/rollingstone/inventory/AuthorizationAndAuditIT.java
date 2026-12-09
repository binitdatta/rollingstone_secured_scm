package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/**
 * AC6 (deny by default; human roles and machine scopes per WMS §16; agents act only within their scopes) and AC7
 * (every change and every denial is audited in the same transaction, with no token in the record or the logs).
 * FEDRAMP §5, §10, §18; WMS §15.
 */
class AuthorizationAndAuditIT extends InventoryITBase {

    @Test
    void aPickerCannotReadAvailabilityOrPostReceipts() {
        String picker = humanToken("tenant-a", "picker");
        assertThat(get("/v1/inventory/availability?warehouseId=WH-1&sku=X", picker).statusCode()).isEqualTo(403);
        assertThat(post("/v1/inventory/receipts", picker, key(), receipt(sku(), 1)).statusCode()).isEqualTo(403);
    }

    @Test
    void anInventoryControllerMayReadAvailabilityButNotReserve() {
        String controller = humanToken("tenant-a", "controller");
        assertThat(get("/v1/inventory/availability?warehouseId=WH-1&sku=X", controller).statusCode()).isEqualTo(200);
        String balanceId = receive("tenant-a", sku(), 5);
        assertThat(post("/v1/inventory/reservations", controller, key(), reservation(balanceId, 1, false)).statusCode())
                .isEqualTo(403);
        assertThat(quantities(balanceId)).containsExactly(5, 0);
    }

    @Test
    void anAiAgentActsOnlyWithinItsGrantedScopes() {
        String agent = serviceToken("tenant-a", AGENT);
        assertThat(get("/v1/inventory/availability?warehouseId=WH-1&sku=X", agent).statusCode()).isEqualTo(200);
        String balanceId = receive("tenant-a", sku(), 5);
        assertThat(post("/v1/inventory/reservations", agent, key(), reservation(balanceId, 1, false)).statusCode())
                .isEqualTo(403);
        JsonNode denial = latestAudit("authorization", "DENIED", "rollingstone-replenishment-agent-client");
        assertThat(denial.get("actorType").asString()).isEqualToIgnoringCase("ai");
    }

    @Test
    void scopesDoNotCrossOperations() {
        String inbound = serviceToken("tenant-a", INBOUND);
        String balanceId = receive("tenant-a", sku(), 5);
        assertThat(post("/v1/inventory/reservations", inbound, key(), reservation(balanceId, 1, false)).statusCode())
                .isEqualTo(403);
        assertThat(post("/v1/inventory/receipts", serviceToken("tenant-a", WAVE), key(), receipt(sku(), 1)).statusCode())
                .isEqualTo(403);
    }

    @Test
    void unauthenticatedRequestsAreRejected() {
        assertThat(get("/v1/inventory/availability?warehouseId=WH-1&sku=X", null).statusCode()).isEqualTo(401);
        assertThat(post("/v1/inventory/receipts", null, key(), receipt(sku(), 1)).statusCode()).isEqualTo(401);
    }

    @Test
    void aSuccessfulReservationIsAuditedWithEveryRequiredField() {
        String balanceId = receive("tenant-a", sku(), 50);
        HttpResponse<String> created = reserve("tenant-a", balanceId, 10, false);
        String id = json(created).get("id").asString();
        JsonNode event = auditFor("inventory.reserve", id);
        assertThat(event.get("outcome").asString()).isEqualTo("SUCCESS");
        assertThat(event.get("tenant").asString()).isEqualTo("tenant-a");
        assertThat(event.get("client").asString()).isEqualTo(WAVE);
        assertThat(event.get("actorType").asString()).isEqualToIgnoringCase("service");
        assertThat(event.get("service").asString()).isEqualTo("rollingstone-inventory-service");
        for (String field : List.of("eventId", "timestamp", "subject", "eventType", "resource", "authorizationDecision",
                "policyVersion", "correlationId", "authMethod")) {
            assertThat(event.hasNonNull(field)).as(field).isTrue();
        }
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload LIKE ?",
                "%" + id + "%")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void aRejectedReservationIsAuditedAsAFailureAndChangesNothing() {
        String balanceId = receive("tenant-a", sku(), 5);
        long before = count("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE '%inventory.reserve%' AND payload LIKE '%FAILURE%'");
        assertThat(reserve("tenant-a", balanceId, 6, false).statusCode()).isEqualTo(409);
        long after = count("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE '%inventory.reserve%' AND payload LIKE '%FAILURE%'");
        assertThat(after).isEqualTo(before + 1);
        assertThat(count("SELECT COUNT(*) FROM reservation WHERE balance_id = ?", balanceId)).isZero();
    }

    @Test
    void auditRecordsNeverContainTokens() {
        String token = serviceToken("tenant-a", WAVE);
        receive("tenant-a", sku(), 1);
        get("/v1/inventory/availability?warehouseId=WH-1&sku=X", token);
        String signature = token.substring(token.lastIndexOf('.') + 1);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE ?", "%" + signature + "%")).isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE '%eyJ%'")).isZero();
    }

    private JsonNode auditFor(String action, String resourceId) {
        List<JsonNode> events = jdbc.sql("SELECT payload FROM audit_outbox WHERE payload LIKE ? ORDER BY id")
                .param("%" + resourceId + "%").query(String.class).list().stream().map(JSON::readTree)
                .filter(event -> action.equals(event.path("action").asString())).toList();
        assertThat(events).as(action + " " + resourceId).hasSize(1);
        return events.get(0);
    }

    private JsonNode latestAudit(String eventType, String outcome, String client) {
        List<JsonNode> events = jdbc.sql("SELECT payload FROM audit_outbox WHERE event_type = ? ORDER BY id DESC LIMIT 50")
                .param(eventType).query(String.class).list().stream().map(JSON::readTree)
                .filter(event -> outcome.equals(event.path("outcome").asString())
                        && client.equals(event.path("client").asString()))
                .toList();
        assertThat(events).as(eventType + "/" + outcome + "/" + client).isNotEmpty();
        return events.get(0);
    }
}

package com.rollingstone.masterdata;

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
 * Business partners: stores take effect at once; suppliers, carriers and inventory owners are created INACTIVE and
 * become ACTIVE only when a different person approves (AC8); identifier changes and status changes of those types wait
 * for approval; validation, If-Match, roles (403), owner scope (404), events and audit (AC12).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §6 AC8, AC12; WMS §04 "Business partners"; ADR-0006 §5.
 */
class PartnerApiIT extends MasterDataITBase {

    static final String POLICY_VERSION = "masterdata-v1+" + RollingstonePolicy.VERSION;

    @Test
    void aStoreIsActiveAtOnceAndPublishedAsPartnerChanged() {
        Person maker = maintainer("tenant-a");
        String id = "STORE-" + UUID.randomUUID().toString().substring(0, 8);
        String gln = gs1(13);
        HttpResponse<String> created = require(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId", id,
                "type", "STORE", "name", "Store 42", "address", Map.of("line1", "1 Main St", "city", "Springfield",
                        "country", "US"), "timeZone", "America/Chicago",
                "identifiers", List.of(Map.of("scheme", "GLN", "value", gln), Map.of("scheme", "STORE_NUMBER", "value", "42")),
                "serviceCalendar", List.of(Map.of("day", "MONDAY", "opens", "06:00", "closes", "14:00")))), 201);
        JsonNode view = json(created);
        assertThat(view.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(view.get("pendingChangeRequestId").isNull()).isTrue();
        assertThat(etag(created)).isEqualTo("\"v1\"");
        assertThat(view.get("serviceCalendar").get(0).get("opens").asString()).isEqualTo("06:00");
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND aggregate_id = ?"
                + " AND envelope->>'$.payload.serviceCalendar[0].opens' = '06:00'", id)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'PartnerChanged'"
                + " AND aggregate_id = ? AND envelope->>'$.payload.status' = 'ACTIVE'"
                + " AND JSON_TYPE(envelope->'$.facility') = 'NULL'", id)).isEqualTo(1);

        // Not sensitive: name and calendar change at once, with If-Match.
        String path = "/v1/masterdata/partners/" + id;
        Map<String, Object> rename = Map.of("name", "Store 42 (renamed)", "timeZone", "America/Chicago");
        assertThat(put(path, maker.token(), rename).statusCode()).isEqualTo(428);
        assertThat(put(path, maker.token(), rename, "If-Match", "\"v9\"").statusCode()).isEqualTo(412);
        assertThat(etag(require(put(path, maker.token(), rename, "If-Match", "\"v1\""), 200))).isEqualTo("\"v2\"");

        // A store's status is not sensitive either.
        HttpResponse<String> inactive = require(post(path + "/deactivate", maker.token(), Map.of(), "If-Match",
                "\"v2\""), 200);
        assertThat(json(inactive).get("status").asString()).isEqualTo("INACTIVE");

        // Identifiers always are (ADR-0006 §5, item 2).
        HttpResponse<String> proposed = require(put(path + "/identifiers", maker.token(), Map.of("identifiers",
                List.of(Map.of("scheme", "GLN", "value", gln))), "If-Match", "\"v3\""), 202);
        assertThat(json(proposed).get("kind").asString()).isEqualTo("PARTNER_IDENTIFIERS");
        assertThat(json(require(get(path, maker.token()), 200)).get("identifiers")).hasSize(2);
    }

    @Test
    void aNewSupplierIsInactiveUntilADifferentPersonApprovesIt() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String id = "SUP-" + UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> created = require(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId", id,
                "type", "SUPPLIER", "name", "Synthetic Supplies", "reason", "New vendor for Q1",
                "identifiers", List.of(Map.of("scheme", "DUNS", "value", "123456789")))), 201);
        JsonNode view = json(created);
        assertThat(view.get("status").asString()).isEqualTo("INACTIVE");
        String requestId = view.get("pendingChangeRequestId").asString();
        String request = "/v1/masterdata/change-requests/" + requestId;

        JsonNode pending = json(require(get(request, checker.token()), 200));
        assertThat(pending.get("kind").asString()).isEqualTo("PARTNER_ACTIVATION");
        assertThat(pending.get("status").asString()).isEqualTo("PENDING");
        assertThat(pending.get("maker").asString()).isEqualTo(maker.subject());
        assertThat(pending.get("before").get("status").asString()).isEqualTo("INACTIVE");
        assertThat(pending.get("after").get("status").asString()).isEqualTo("ACTIVE");
        assertThat(pending.get("makerReason").asString()).isEqualTo("New vendor for Q1");
        assertThat(json(get("/v1/masterdata/change-requests", checker.token())).valueStream()
                .map(r -> r.get("requestId").asString())).contains(requestId);

        // The maker cannot approve it, not even holding the approver role too (ADR-0006 §5).
        String both = REALMS.human("tenant-a", maker.subject(), AUDIENCE, MAINTAINER, APPROVER);
        assertThat(post(request + "/approve", both, Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(403);
        assertThat(post(request + "/approve", maker.token(), Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(403);
        assertThat(json(get("/v1/masterdata/partners/" + id, maker.token())).get("status").asString())
                .isEqualTo("INACTIVE");

        HttpResponse<String> approved = require(post(request + "/approve", checker.token(),
                Map.of("reason", "Vendor vetted"), "If-Match", "\"v1\""), 200);
        assertThat(json(approved).get("status").asString()).isEqualTo("APPROVED");
        assertThat(json(approved).get("checker").asString()).isEqualTo(checker.subject());
        assertThat(json(approved).get("decisionReason").asString()).isEqualTo("Vendor vetted");
        JsonNode active = json(require(get("/v1/masterdata/partners/" + id, maker.token()), 200));
        assertThat(active.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(active.get("pendingChangeRequestId").isNull()).isTrue();
        // The event of the approved change names its request as the cause.
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND aggregate_id = ?"
                + " AND envelope->>'$.payload.status' = 'ACTIVE' AND envelope->>'$.causationId' = ?", id, requestId))
                .isEqualTo(1);
        // Decided once.
        assertThat(post(request + "/approve", checker.token(), Map.of(), "If-Match", "\"v2\"").statusCode())
                .isEqualTo(409);

        // Deactivating it is sensitive too: 202, and still ACTIVE until approved.
        String partnerPath = "/v1/masterdata/partners/" + id;
        HttpResponse<String> deactivation = require(post(partnerPath + "/deactivate", maker.token(),
                Map.of("reason", "Contract ended"), "If-Match", etag(get(partnerPath, maker.token()))), 202);
        assertThat(json(deactivation).get("kind").asString()).isEqualTo("PARTNER_DEACTIVATION");
        assertThat(json(get(partnerPath, maker.token())).get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    void identifierChangesWaitForApprovalAndStayUniquePerTenant() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String carrier = partner("tenant-a", maker, checker, "CARRIER");
        String path = "/v1/masterdata/partners/" + carrier;
        String etag = etag(get(path, maker.token()));

        assertThat(put(path + "/identifiers", maker.token(), Map.of("identifiers", List.of(Map.of("scheme", "SCAC",
                "value", "toolong"))), "If-Match", etag).statusCode()).isEqualTo(400);
        assertThat(put(path + "/identifiers", maker.token(), Map.of("identifiers", List.of(Map.of("scheme", "GLN",
                "value", "1234567890123"))), "If-Match", etag).statusCode()).as("wrong GS1 check digit").isEqualTo(400);

        String scac = new java.util.Random().ints(4, 'A', 'Z' + 1).collect(StringBuilder::new,
                StringBuilder::appendCodePoint, StringBuilder::append).toString();
        Map<String, Object> change = Map.of("identifiers", List.of(Map.of("scheme", "SCAC", "value", scac),
                Map.of("scheme", "EDI", "value", "ZZ:" + carrier)), "reason", "Carrier onboarding");
        HttpResponse<String> proposed = require(put(path + "/identifiers", maker.token(), change, "If-Match", etag), 202);
        String request = "/v1/masterdata/change-requests/" + json(proposed).get("requestId").asString();
        assertThat(json(proposed).get("before").get("identifiers")).isEmpty();
        assertThat(json(proposed).get("after").get("identifiers")).hasSize(2);
        // One pending change per record.
        assertThat(post(path + "/deactivate", maker.token(), Map.of(), "If-Match", etag).statusCode()).isEqualTo(409);
        assertThat(json(get(path, maker.token())).get("identifiers")).isEmpty();

        require(post(request + "/approve", checker.token(), Map.of(), "If-Match", "\"v1\""), 200);
        assertThat(json(get(path, maker.token())).get("identifiers").valueStream().map(i -> i.get("scheme").asString()))
                .as("in scheme order").containsExactly("SCAC", "EDI");

        // Another partner cannot claim the same identifier.
        String other = partner("tenant-a", maker, checker, "CARRIER");
        assertThat(put("/v1/masterdata/partners/" + other + "/identifiers", maker.token(), Map.of("identifiers",
                List.of(Map.of("scheme", "EDI", "value", "ZZ:" + carrier))), "If-Match",
                etag(get("/v1/masterdata/partners/" + other, maker.token()))).statusCode()).isEqualTo(409);
    }

    @Test
    void rolesDecideWhoMaintainsAndApproves() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        Person picker = person("tenant-a", List.of(AccessEvents.Grant.facility("WH1")), "picker");
        Map<String, Object> store = Map.of("partnerId", "ST-" + UUID.randomUUID().toString().substring(0, 8),
                "type", "STORE", "name", "Store");
        assertThat(post("/v1/masterdata/partners", picker.token(), store).statusCode()).isEqualTo(403);
        assertThat(post("/v1/masterdata/partners", checker.token(), store).statusCode()).as("checkers do not make")
                .isEqualTo(403);
        String supplier = partner("tenant-a", maker, checker, "SUPPLIER");
        // Anyone of the tenant with a scope reads partners; only makers and checkers see change requests.
        assertThat(get("/v1/masterdata/partners/" + supplier, picker.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/masterdata/change-requests", picker.token()).statusCode()).isEqualTo(403);
        // Workloads read master data from its events, never here.
        String workload = REALMS.token("tenant-a", AUDIENCE, claims -> claims.claim("realm_access",
                Map.of("roles", List.of(MAINTAINER))));
        assertThat(get("/v1/masterdata/partners", workload).statusCode()).isEqualTo(403);
        assertThat(post("/v1/masterdata/partners", workload, store).statusCode()).isEqualTo(403);
        // Tokens for another service's audience are refused.
        assertThat(get("/v1/masterdata/partners", REALMS.human("tenant-a", maker.subject(),
                "rollingstone-access-service", MAINTAINER)).statusCode()).isEqualTo(401);
        // Deny by default: a person without a scope record sees nothing.
        String unscoped = REALMS.human("tenant-a", UUID.randomUUID().toString(), AUDIENCE, MAINTAINER);
        assertThat(get("/v1/masterdata/partners/" + supplier, unscoped).statusCode()).isEqualTo(404);
        assertThat(json(get("/v1/masterdata/partners", unscoped)).get("partners")).isEmpty();
        // Changing shared master data needs a tenant-wide grant: a maker scoped to one warehouse cannot.
        Person local = person("tenant-a", List.of(AccessEvents.Grant.facility("WH1")), MAINTAINER);
        assertThat(post("/v1/masterdata/partners", local.token(), store).statusCode()).isEqualTo(404);
    }

    @Test
    void anOwnerScopedPersonSeesOnlyTheirOwnInventoryOwner() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String mine = owner("tenant-a", maker, checker);
        String theirs = owner("tenant-a", maker, checker);
        String supplier = partner("tenant-a", maker, checker, "SUPPLIER");
        Person client = person("tenant-a", List.of(new AccessEvents.Grant("ALL", null, mine)), "inventory-controller");
        assertThat(get("/v1/masterdata/partners/" + mine, client.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/masterdata/partners/" + theirs, client.token()).statusCode()).isEqualTo(404);
        assertThat(get("/v1/masterdata/partners/" + supplier, client.token()).statusCode()).isEqualTo(200);
        List<String> listed = json(get("/v1/masterdata/partners?type=INVENTORY_OWNER&limit=500", client.token()))
                .get("partners").valueStream().map(p -> p.get("partnerId").asString()).toList();
        assertThat(listed).contains(mine).doesNotContain(theirs);
    }

    @Test
    void everyStepIsAuditedWithTheSubjectPolicyVersionAndOutcome() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        partner("tenant-a", maker, checker, "SUPPLIER");
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.action' = 'masterdata.partner.create' AND payload->>'$.outcome' = 'SUCCESS'"
                + " AND payload->>'$.policyVersion' = ?", maker.subject(), POLICY_VERSION)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.action' = 'masterdata.change.approve' AND payload->>'$.outcome' = 'SUCCESS'"
                + " AND payload->>'$.policyVersion' = ?", checker.subject(), POLICY_VERSION)).isEqualTo(1);
        // A refused approval is audited as a denial.
        String id = "SUP-" + UUID.randomUUID().toString().substring(0, 8);
        String request = json(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId", id, "type", "SUPPLIER",
                "name", "Self-approved?"))).get("pendingChangeRequestId").asString();
        String both = REALMS.human("tenant-a", maker.subject(), AUDIENCE, MAINTAINER, APPROVER);
        assertThat(post("/v1/masterdata/change-requests/" + request + "/approve", both, Map.of(), "If-Match", "\"v1\"")
                .statusCode()).isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.authorizationDecision' = 'DENY'", maker.subject())).isGreaterThanOrEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.action' = 'masterdata.change.approve' AND payload->>'$.outcome' = 'FAILURE'",
                maker.subject())).isEqualTo(1);
    }
}

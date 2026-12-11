package com.rollingstone.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataTypes.BarcodeType;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeKind;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeStatus;
import com.rollingstone.masterdata.domain.MasterDataTypes.IdentifierScheme;
import com.rollingstone.masterdata.domain.MasterDataTypes.PartnerType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;
import com.rollingstone.masterdata.domain.MasterDataTypes.TargetType;
import com.rollingstone.masterdata.domain.Partner;
import com.rollingstone.masterdata.persistence.ChangeRequestStore;
import com.rollingstone.masterdata.persistence.ItemStore;
import com.rollingstone.masterdata.persistence.PartnerStore;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.security.token.ActorType;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;

/**
 * DEV-02 control 5 for the master-data service: tenant-b's maker and checker, with tenant-wide scope in tenant-b, can
 * neither see nor change tenant-a's partners, items or change requests through any endpoint (404, indistinguishable
 * from missing; ADR-0002); the same IDs, SKUs, identifiers and barcodes are independent in each tenant; and the stores
 * never return or change another tenant's rows. The coverage gate fails if an endpoint or SQL method has no test here.
 *
 * <p>Implements: DEV-02 control 5; DEV-03; ADR-0002; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC4.
 */
class CrossTenantIT extends MasterDataITBase {

    static final TenantKey A = TenantKey.of("tenant-a");
    static final TenantKey B = TenantKey.of("tenant-b");

    @Autowired
    ApplicationContext context;

    @Autowired
    PartnerStore partners;

    @Autowired
    ItemStore items;

    @Autowired
    ChangeRequestStore requests;

    @Test
    @CrossTenantTest(endpoints = { "GET /v1/masterdata/partners", "GET /v1/masterdata/partners/{partnerId}",
            "GET /v1/masterdata/items", "GET /v1/masterdata/items/{ownerId}/{sku}",
            "GET /v1/masterdata/barcodes/{barcode}", "GET /v1/masterdata/change-requests",
            "GET /v1/masterdata/change-requests/{requestId}" })
    void anotherTenantsMasterDataIsNotFound() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String owner = owner("tenant-a", maker, checker);
        String sku = newSku();
        String gtin = gs1(13);
        require(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", owner, "sku", sku, "description", "A's",
                "baseUom", "EA", "barcodes", List.of(Map.of("value", gtin, "type", "GTIN", "uom", "EA")))), 201);
        String request = json(require(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId",
                "SUP-" + UUID.randomUUID().toString().substring(0, 8), "type", "SUPPLIER", "name", "A's vendor")), 201))
                .get("pendingChangeRequestId").asString();

        String b = approver("tenant-b").token();
        String bMaker = maintainer("tenant-b").token();
        assertThat(get("/v1/masterdata/partners/" + owner, b).statusCode()).isEqualTo(404);
        assertThat(json(get("/v1/masterdata/partners?limit=500", b)).get("partners").valueStream()
                .map(p -> p.get("partnerId").asString())).doesNotContain(owner);
        assertThat(get("/v1/masterdata/items/" + owner + "/" + sku, b).statusCode()).isEqualTo(404);
        assertThat(json(get("/v1/masterdata/items?ownerId=" + owner, b)).get("items")).isEmpty();
        assertThat(get("/v1/masterdata/barcodes/" + gtin, b).statusCode()).isEqualTo(404);
        assertThat(get("/v1/masterdata/change-requests/" + request, b).statusCode()).isEqualTo(404);
        assertThat(json(get("/v1/masterdata/change-requests?limit=500", bMaker)).valueStream()
                .map(r -> r.get("requestId").asString())).doesNotContain(request);
        // X-Tenant-ID is never a source of tenant context (FEDRAMP §8).
        assertThat(send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port
                + "/v1/masterdata/partners/" + owner)).header("Authorization", "Bearer " + b)
                .header("X-Tenant-ID", "tenant-a").GET().build()).statusCode()).isEqualTo(404);
    }

    @Test
    @CrossTenantTest(endpoints = { "POST /v1/masterdata/partners", "PUT /v1/masterdata/partners/{partnerId}",
            "PUT /v1/masterdata/partners/{partnerId}/identifiers", "POST /v1/masterdata/partners/{partnerId}/activate",
            "POST /v1/masterdata/partners/{partnerId}/deactivate" })
    void anotherTenantsPartnersCannotBeChangedAndTheirIdsAreFree() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String store = partner("tenant-a", maker, checker, "STORE");
        String path = "/v1/masterdata/partners/" + store;
        String b = maintainer("tenant-b").token();
        assertThat(put(path, b, Map.of("name", "Taken"), "If-Match", "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(put(path + "/identifiers", b, Map.of("identifiers", List.of(Map.of("scheme", "DUNS", "value",
                "987654321"))), "If-Match", "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(post(path + "/deactivate", b, Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(post(path + "/activate", b, Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(json(get(path, maker.token())).get("version").asLong()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM change_request WHERE tenant_id = 'tenant-b' AND target_id = ?", store))
                .isZero();
        // IDs are unique per tenant: tenant-b can have a partner with the same ID.
        assertThat(post("/v1/masterdata/partners", b, Map.of("partnerId", store, "type", "STORE", "name",
                "Tenant B's own")).statusCode()).isEqualTo(201);
        assertThat(json(get(path, maker.token())).get("name").asString()).startsWith("Synthetic");
    }

    @Test
    @CrossTenantTest(endpoints = { "POST /v1/masterdata/items", "PUT /v1/masterdata/items/{ownerId}/{sku}",
            "PUT /v1/masterdata/items/{ownerId}/{sku}/tracking", "PUT /v1/masterdata/items/{ownerId}/{sku}/uom-conversions",
            "POST /v1/masterdata/change-requests/{requestId}/approve",
            "POST /v1/masterdata/change-requests/{requestId}/reject",
            "POST /v1/masterdata/change-requests/{requestId}/withdraw" })
    void anotherTenantsItemsAndRequestsCannotBeChanged() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String owner = owner("tenant-a", maker, checker);
        String sku = newSku();
        item(maker.token(), owner, sku);
        String path = "/v1/masterdata/items/" + owner + "/" + sku;
        String request = "/v1/masterdata/change-requests/" + json(require(put(path + "/tracking", maker.token(),
                Map.of("lotTracked", true, "serialTracked", false), "If-Match", "\"v1\""), 202)).get("requestId")
                .asString();

        String b = maintainer("tenant-b").token();
        String bChecker = approver("tenant-b").token();
        assertThat(post("/v1/masterdata/items", b, Map.of("ownerId", owner, "sku", newSku(), "description", "Into A",
                "baseUom", "EA")).statusCode()).as("tenant-a's owner does not exist in tenant-b").isEqualTo(400);
        assertThat(put(path, b, Map.of("description", "Taken", "status", "INACTIVE"), "If-Match", "\"v1\"")
                .statusCode()).isEqualTo(404);
        assertThat(put(path + "/tracking", b, Map.of("lotTracked", false, "serialTracked", true), "If-Match", "\"v1\"")
                .statusCode()).isEqualTo(404);
        assertThat(put(path + "/uom-conversions", b, Map.of("uomConversions", List.of()), "If-Match", "\"v1\"")
                .statusCode()).isEqualTo(404);
        assertThat(post(request + "/approve", bChecker, Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(post(request + "/reject", bChecker, Map.of("reason", "Theirs"), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(404);
        assertThat(post(request + "/withdraw", b, Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(404);
        assertThat(json(get(request, checker.token())).get("status").asString()).isEqualTo("PENDING");
        assertThat(json(get(path, maker.token())).get("version").asLong()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-b' AND aggregate_id = ?",
                owner + "/" + sku)).isZero();
    }

    @Test
    @CrossTenantTest(sqlAccess = { "PartnerStore#find", "PartnerStore#list", "PartnerStore#insert",
            "PartnerStore#update", "PartnerStore#identifiedBy" })
    void thePartnerStoreKeepsTenantsApart() {
        String id = "P-" + UUID.randomUUID().toString().substring(0, 8);
        String gln = gs1(13);
        Instant now = Instant.now();
        Partner partner = new Partner(id, PartnerType.SUPPLIER, "A's", Partner.Address.NONE, null,
                List.of(new Partner.Identifier(IdentifierScheme.GLN, gln)), List.of(), Status.ACTIVE, 1);
        assertThat(partners.insert(A, partner, "test", now)).isTrue();

        assertThat(partners.find(B, id)).isEmpty();
        assertThat(partners.list(B, null, null, null, 500, ScopeFilter.unrestricted())).extracting(Partner::partnerId)
                .doesNotContain(id);
        assertThat(partners.identifiedBy(B, IdentifierScheme.GLN, gln)).isEmpty();
        assertThat(partners.update(B, partner.with(Status.INACTIVE), 1, "test", now)).isFalse();
        // The same ID and GLN in tenant-b are another partner.
        assertThat(partners.insert(B, partner, "test", now)).isTrue();

        assertThat(partners.find(A, id).orElseThrow().status()).isEqualTo(Status.ACTIVE);
        assertThat(partners.find(A, id).orElseThrow().identifiers()).hasSize(1);
        assertThat(partners.identifiedBy(A, IdentifierScheme.GLN, gln)).contains(id);
        assertThat(partners.list(A, PartnerType.SUPPLIER, null, null, 500, ScopeFilter.unrestricted()))
                .extracting(Partner::partnerId).contains(id);
    }

    @Test
    @CrossTenantTest(sqlAccess = { "ItemStore#find", "ItemStore#findByBarcode", "ItemStore#list", "ItemStore#insert",
            "ItemStore#update", "ChangeRequestStore#insert", "ChangeRequestStore#find", "ChangeRequestStore#pendingFor",
            "ChangeRequestStore#list", "ChangeRequestStore#decide" })
    void theItemAndChangeRequestStoresKeepTenantsApart() {
        String owner = "O-" + UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        for (TenantKey tenant : List.of(A, B)) {
            partners.insert(tenant, new Partner(owner, PartnerType.INVENTORY_OWNER, "Owner", Partner.Address.NONE, null,
                    List.of(), List.of(), Status.ACTIVE, 1), "test", now);
        }
        String gtin = gs1(13);
        Item item = new Item(owner, "SKU-1", "A's", "EA", Item.Dimensions.NONE, Item.Pallet.NONE,
                new Item.Tracking(false, false), List.of(new Item.UomConversion("CS", 12)),
                List.of(new Item.Barcode(gtin, BarcodeType.GTIN, "EA")), Status.ACTIVE, 1);
        assertThat(items.insert(A, item, "test", now)).isTrue();

        assertThat(items.find(B, owner, "SKU-1")).isEmpty();
        assertThat(items.findByBarcode(B, gtin)).isEmpty();
        assertThat(items.list(B, owner, null, null, null, 500, ScopeFilter.unrestricted())).isEmpty();
        assertThat(items.update(B, item.with(new Item.Tracking(true, true)), 1, "test", now)).isFalse();
        // The same SKU and barcode in tenant-b are another item.
        assertThat(items.insert(B, item, "test", now)).isTrue();
        assertThat(items.find(A, owner, "SKU-1").orElseThrow().tracking().lotTracked()).isFalse();
        assertThat(items.findByBarcode(A, gtin)).isPresent();
        assertThat(items.list(A, owner, null, null, null, 500, ScopeFilter.unrestricted())).hasSize(1);

        JsonMapper mapper = new JsonMapper();
        String requestId = UUID.randomUUID().toString();
        requests.insert(A, new ChangeRequest(requestId, ChangeKind.ITEM_TRACKING, TargetType.ITEM, owner + "/SKU-1", owner,
                mapper.readTree("{\"lotTracked\":false}"), mapper.readTree("{\"lotTracked\":true}"), null,
                ChangeStatus.PENDING, "maker-a", ActorType.HUMAN, now, null, null, null, null, 1));
        assertThat(requests.find(B, requestId)).isEmpty();
        assertThat(requests.pendingFor(B, TargetType.ITEM, owner + "/SKU-1")).isEmpty();
        assertThat(requests.list(B, ChangeStatus.PENDING, TargetType.ITEM, owner + "/SKU-1", 100,
                ScopeFilter.unrestricted())).isEmpty();
        assertThat(requests.decide(B, requestId, 1, ChangeStatus.APPROVED, "checker-b", ActorType.HUMAN, null, now))
                .isFalse();
        assertThat(requests.find(A, requestId).orElseThrow().status()).isEqualTo(ChangeStatus.PENDING);
        assertThat(requests.pendingFor(A, TargetType.ITEM, owner + "/SKU-1")).contains(requestId);
        assertThat(requests.list(A, ChangeStatus.PENDING, TargetType.ITEM, owner + "/SKU-1", 100,
                ScopeFilter.unrestricted())).hasSize(1);
        // Tenant-b may have its own pending request for its own item of the same key.
        requests.insert(B, new ChangeRequest(UUID.randomUUID().toString(), ChangeKind.ITEM_TRACKING, TargetType.ITEM,
                owner + "/SKU-1", owner, mapper.readTree("{}"), mapper.readTree("{}"), null, ChangeStatus.PENDING,
                "maker-b", ActorType.HUMAN, now, null, null, null, null, 1));
        assertThat(requests.decide(A, requestId, 1, ChangeStatus.APPROVED, "checker-a", ActorType.HUMAN, null, now))
                .isTrue();
    }

    @Test
    void everyEndpointAndSqlMethodHasACrossTenantTest() {
        CrossTenantCoverage.Report report = CrossTenantCoverage.analyze(context, "com.rollingstone.masterdata",
                "com.rollingstone.masterdata");
        assertThat(report.required()).contains("POST /v1/masterdata/change-requests/{requestId}/approve",
                "sql ChangeRequestStore#decide");
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.masterdata", "com.rollingstone.masterdata");
    }
}

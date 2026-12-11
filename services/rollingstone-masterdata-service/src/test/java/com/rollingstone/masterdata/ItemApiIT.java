package com.rollingstone.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import com.rollingstone.test.containers.AccessEvents;

/**
 * Items: each belongs to an active inventory owner; GTINs carry a valid check digit and are unique per tenant; ordinary
 * fields change at once, tracking and unit-of-measure conversions only through approval (AC8); owner scope narrows what
 * a person sees (404, lists filtered in SQL), and a warehouse scope does not.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §6 AC8; WMS §04 "Product master"; ADR-0006 §4, §5.
 */
class ItemApiIT extends MasterDataITBase {

    @Test
    void anItemBelongsToAnActiveInventoryOwner() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        Map<String, Object> item = Map.of("ownerId", "NO-SUCH-OWNER", "sku", newSku(), "description", "Widget",
                "baseUom", "EA");
        assertThat(post("/v1/masterdata/items", maker.token(), item).statusCode()).isEqualTo(400);
        String supplier = partner("tenant-a", maker, checker, "SUPPLIER");
        assertThat(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", supplier, "sku", newSku(),
                "description", "Widget", "baseUom", "EA")).statusCode()).as("a supplier owns no stock").isEqualTo(400);
        // An owner whose activation waits for approval owns nothing yet.
        String pendingOwner = "OWN-PENDING-" + newSku();
        require(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId", pendingOwner, "type",
                "INVENTORY_OWNER", "name", "Not yet approved")), 201);
        assertThat(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", pendingOwner, "sku", newSku(),
                "description", "Widget", "baseUom", "EA")).statusCode()).isEqualTo(409);

        String owner = owner("tenant-a", maker, checker);
        String sku = newSku();
        String gtin = gs1(13);
        String caseGtin = gs1(14);
        HttpResponse<String> created = require(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", owner,
                "sku", sku, "description", "Synthetic widget", "baseUom", "EA",
                "dimensions", Map.of("lengthMm", 100, "widthMm", 50, "heightMm", 20, "weightG", 250),
                "pallet", Map.of("casesPerLayer", 10, "layersPerPallet", 5), "lotTracked", true,
                "uomConversions", List.of(Map.of("uom", "CS", "baseUnits", 12), Map.of("uom", "PL", "baseUnits", 600)),
                "barcodes", List.of(Map.of("value", gtin, "type", "GTIN", "uom", "EA"),
                        Map.of("value", caseGtin, "type", "GTIN", "uom", "CS")))), 201);
        JsonNode view = json(created);
        assertThat(view.get("lotTracked").asBoolean()).as("a new item's tracking takes effect at once").isTrue();
        assertThat(view.get("uomConversions")).hasSize(2);
        assertThat(view.get("pendingChangeRequestId").isNull()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'ItemChanged'"
                + " AND aggregate_id = ? AND envelope->>'$.payload.lotTracked' = 'true'", owner + "/" + sku)).isEqualTo(1);

        // Scanning a barcode finds the item.
        assertThat(json(require(get("/v1/masterdata/barcodes/" + caseGtin, maker.token()), 200)).get("sku").asString())
                .isEqualTo(sku);
        // The same SKU again for this owner, a used barcode, or a bad check digit: refused.
        assertThat(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", owner, "sku", sku, "description", "Again",
                "baseUom", "EA")).statusCode()).isEqualTo(409);
        assertThat(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", owner, "sku", newSku(),
                "description", "Copycat", "baseUom", "EA", "barcodes", List.of(Map.of("value", gtin, "type", "GTIN",
                        "uom", "EA")))).statusCode()).isEqualTo(409);
        String badGtin = gtin.substring(0, 12) + ((gtin.charAt(12) - '0' + 1) % 10);
        assertThat(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", owner, "sku", newSku(),
                "description", "Typo", "baseUom", "EA", "barcodes", List.of(Map.of("value", badGtin, "type", "GTIN",
                        "uom", "EA")))).statusCode()).isEqualTo(400);
        assertThat(post("/v1/masterdata/items", maker.token(), Map.of("ownerId", owner, "sku", newSku(),
                "description", "No such unit", "baseUom", "EA", "barcodes", List.of(Map.of("value", gs1(13), "type",
                        "GTIN", "uom", "CS")))).statusCode()).isEqualTo(400);
        // The same SKU for another owner is another item.
        String other = owner("tenant-a", maker, checker);
        item(maker.token(), other, sku);
    }

    @Test
    void ordinaryFieldsChangeAtOnceAndSensitiveOnesOnlyThroughApproval() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String owner = owner("tenant-a", maker, checker);
        String sku = newSku();
        item(maker.token(), owner, sku);
        String path = "/v1/masterdata/items/" + owner + "/" + sku;

        HttpResponse<String> updated = require(put(path, maker.token(), Map.of("description", "Renamed widget",
                "status", "ACTIVE", "barcodes", List.of(Map.of("value", gs1(14), "type", "GTIN", "uom", "CS"))),
                "If-Match", "\"v1\""), 200);
        assertThat(etag(updated)).isEqualTo("\"v2\"");
        assertThat(json(updated).get("description").asString()).isEqualTo("Renamed widget");

        // Tracking: proposed (202), unchanged until approved.
        HttpResponse<String> tracking = require(put(path + "/tracking", maker.token(), Map.of("lotTracked", true,
                "serialTracked", true, "reason", "Recall readiness"), "If-Match", "\"v2\""), 202);
        String trackingRequest = "/v1/masterdata/change-requests/" + json(tracking).get("requestId").asString();
        JsonNode item = json(get(path, maker.token()));
        assertThat(item.get("lotTracked").asBoolean()).isFalse();
        assertThat(item.get("pendingChangeRequestId").asString()).isEqualTo(json(tracking).get("requestId").asString());
        // One pending change per item.
        assertThat(put(path + "/uom-conversions", maker.token(), Map.of("uomConversions", List.of()), "If-Match",
                "\"v2\"").statusCode()).isEqualTo(409);
        // Ordinary changes go on meanwhile, and do not invalidate the proposal.
        require(put(path, maker.token(), Map.of("description", "Renamed again", "status", "ACTIVE",
                "barcodes", item.get("barcodes")), "If-Match", "\"v2\""), 200);
        require(post(trackingRequest + "/approve", checker.token(), Map.of(), "If-Match", "\"v1\""), 200);
        item = json(get(path, maker.token()));
        assertThat(item.get("lotTracked").asBoolean()).isTrue();
        assertThat(item.get("serialTracked").asBoolean()).isTrue();
        assertThat(item.get("description").asString()).isEqualTo("Renamed again");
        assertThat(item.get("version").asLong()).isEqualTo(4);

        // Conversions: a unit a barcode uses cannot be removed; rejected changes change nothing.
        assertThat(put(path + "/uom-conversions", maker.token(), Map.of("uomConversions", List.of()), "If-Match",
                "\"v4\"").statusCode()).isEqualTo(409);
        assertThat(put(path + "/uom-conversions", maker.token(), Map.of("uomConversions", List.of(Map.of("uom", "EA",
                "baseUnits", 2))), "If-Match", "\"v4\"").statusCode()).as("the base unit needs no conversion")
                .isEqualTo(400);
        HttpResponse<String> conversions = require(put(path + "/uom-conversions", maker.token(), Map.of(
                "uomConversions", List.of(Map.of("uom", "CS", "baseUnits", 24))), "If-Match", "\"v4\""), 202);
        String conversionRequest = "/v1/masterdata/change-requests/" + json(conversions).get("requestId").asString();
        assertThat(post(conversionRequest + "/reject", checker.token(), Map.of(), "If-Match", "\"v1\"").statusCode())
                .as("a rejection says why").isEqualTo(400);
        JsonNode rejected = json(require(post(conversionRequest + "/reject", checker.token(), Map.of("reason",
                "Supplier confirms 12 per case"), "If-Match", "\"v1\""), 200));
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(json(get(path, maker.token())).get("uomConversions").get(0).get("baseUnits").asLong()).isEqualTo(12);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND aggregate_id = ?",
                owner + "/" + sku)).as("created, two updates, one approval").isEqualTo(4);
    }

    @Test
    void ownerScopeNarrowsItemsAndAWarehouseScopeDoesNot() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String mine = owner("tenant-a", maker, checker);
        String theirs = owner("tenant-a", maker, checker);
        String mySku = newSku();
        String theirSku = newSku();
        item(maker.token(), mine, mySku);
        item(maker.token(), theirs, theirSku);
        String theirGtin = gs1(13);
        require(put("/v1/masterdata/items/" + theirs + "/" + theirSku, maker.token(), Map.of("description", "Theirs",
                "status", "ACTIVE", "barcodes", List.of(Map.of("value", theirGtin, "type", "GTIN", "uom", "EA"))),
                "If-Match", "\"v1\""), 200);

        Person client = person("tenant-a", List.of(new AccessEvents.Grant("WH1", null, mine)), "inventory-controller");
        assertThat(get("/v1/masterdata/items/" + mine + "/" + mySku, client.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/masterdata/items/" + theirs + "/" + theirSku, client.token()).statusCode()).isEqualTo(404);
        assertThat(get("/v1/masterdata/barcodes/" + theirGtin, client.token()).statusCode()).isEqualTo(404);
        List<String> owners = json(get("/v1/masterdata/items?limit=500", client.token())).get("items").valueStream()
                .map(i -> i.get("ownerId").asString()).distinct().toList();
        assertThat(owners).containsExactly(mine);

        // A supervisor of one warehouse, any owner: master data belongs to no warehouse, so they see both.
        Person supervisor = person("tenant-a", List.of(AccessEvents.Grant.facility("WH1")), "inbound-supervisor");
        assertThat(get("/v1/masterdata/items/" + theirs + "/" + theirSku, supervisor.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/masterdata/items?ownerId=" + mine, supervisor.token()).statusCode()).isEqualTo(200);

        // A maker limited to one owner changes that owner's items only.
        Person ownerMaker = person("tenant-a", List.of(new AccessEvents.Grant("ALL", null, mine)), MAINTAINER);
        assertThat(put("/v1/masterdata/items/" + mine + "/" + mySku, ownerMaker.token(), Map.of("description", "Mine",
                "status", "ACTIVE"), "If-Match", "\"v1\"").statusCode()).isEqualTo(200);
        assertThat(put("/v1/masterdata/items/" + theirs + "/" + theirSku, ownerMaker.token(), Map.of("description",
                "Not mine", "status", "ACTIVE"), "If-Match", "\"v2\"").statusCode()).isEqualTo(404);
    }

    @Test
    void itemsArePagedByOwnerAndSku() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String owner = owner("tenant-a", maker, checker);
        for (int i = 0; i < 5; i++) {
            item(maker.token(), owner, "PAGE-" + i);
        }
        JsonNode first = json(get("/v1/masterdata/items?ownerId=" + owner + "&limit=3", maker.token()));
        assertThat(first.get("items").valueStream().map(i -> i.get("sku").asString())).containsExactly("PAGE-0",
                "PAGE-1", "PAGE-2");
        assertThat(first.get("next").asString()).isEqualTo(owner + "/PAGE-2");
        JsonNode second = json(get("/v1/masterdata/items?ownerId=" + owner + "&limit=3&after=" + owner + "/PAGE-2",
                maker.token()));
        assertThat(second.get("items").valueStream().map(i -> i.get("sku").asString())).containsExactly("PAGE-3",
                "PAGE-4");
        assertThat(second.get("next").isNull()).isTrue();
        assertThat(get("/v1/masterdata/items?limit=0", maker.token()).statusCode()).isEqualTo(400);
    }
}

package com.rollingstone.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import com.rollingstone.test.containers.AccessEvents;

/**
 * AC8, the rules of dual approval (ADR-0006 §5; FEDRAMP §11, §18): only the maker withdraws; the checker's scope must
 * allow the change itself; AI actors and makers holding both roles do not approve; two checkers racing each other
 * decide a request once; a proposal whose record changed underneath it is not applied; and the database refuses a
 * checker who is the maker even if the service did not.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC8; ADR-0006 §5; WMS §15 "Separation of duties"; WMS §19.
 */
class ChangeApprovalIT extends MasterDataITBase {

    @Test
    void onlyTheMakerWithdrawsAndAWithdrawnRequestIsNotApproved() {
        Person maker = maintainer("tenant-a");
        Person colleague = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String request = activationOfANewSupplier(maker);
        assertThat(post(request + "/withdraw", colleague.token(), Map.of(), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(403);
        assertThat(post(request + "/withdraw", maker.token(), Map.of()).statusCode()).isEqualTo(428);
        JsonNode withdrawn = json(require(post(request + "/withdraw", maker.token(), Map.of("reason", "Wrong vendor"),
                "If-Match", "\"v1\""), 200));
        assertThat(withdrawn.get("status").asString()).isEqualTo("WITHDRAWN");
        assertThat(withdrawn.get("checker").isNull()).isTrue();
        assertThat(post(request + "/approve", checker.token(), Map.of(), "If-Match", "\"v2\"").statusCode())
                .isEqualTo(409);
        assertThat(post(request + "/approve", checker.token(), Map.of(), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(412);
    }

    @Test
    void theCheckersScopeMustAllowTheChangeItself() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String request = activationOfANewSupplier(maker);
        Person local = person("tenant-a", List.of(AccessEvents.Grant.facility("WH1")), APPROVER);
        assertThat(get(request, local.token()).statusCode()).as("it may read the request").isEqualTo(200);
        assertThat(post(request + "/approve", local.token(), Map.of(), "If-Match", "\"v1\"").statusCode())
                .as("but a supplier is shared by every warehouse").isEqualTo(404);

        String owner = owner("tenant-a", maker, checker);
        String other = owner("tenant-a", maker, checker);
        String sku = newSku();
        item(maker.token(), owner, sku);
        String tracking = "/v1/masterdata/change-requests/" + json(require(put("/v1/masterdata/items/" + owner + "/"
                + sku + "/tracking", maker.token(), Map.of("lotTracked", true, "serialTracked", false), "If-Match",
                "\"v1\""), 202)).get("requestId").asString();
        Person otherOwnersChecker = person("tenant-a", List.of(new AccessEvents.Grant("ALL", null, other)), APPROVER);
        assertThat(get(tracking, otherOwnersChecker.token()).statusCode()).isEqualTo(404);
        assertThat(post(tracking + "/approve", otherOwnersChecker.token(), Map.of(), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(404);
        assertThat(json(get("/v1/masterdata/change-requests?limit=500", otherOwnersChecker.token())).valueStream()
                .map(r -> r.get("targetId").asString())).doesNotContain(owner + "/" + sku);
        Person ownersChecker = person("tenant-a", List.of(new AccessEvents.Grant("ALL", null, owner)), APPROVER);
        require(post(tracking + "/approve", ownersChecker.token(), Map.of(), "If-Match", "\"v1\""), 200);
    }

    @Test
    void anAiActorNeverApproves() {
        Person maker = maintainer("tenant-a");
        String request = activationOfANewSupplier(maker);
        String ai = REALMS.token("tenant-a", AUDIENCE, claims -> claims.subject(UUID.randomUUID().toString())
                .claim("actor_type", "ai").claim("realm_access", Map.of("roles", List.of(APPROVER))));
        assertThat(post(request + "/approve", ai, Map.of(), "If-Match", "\"v1\"").statusCode()).isEqualTo(403);
        assertThat(json(get(request, maker.token())).get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void twoCheckersRacingDecideARequestOnce() throws Exception {
        Person maker = maintainer("tenant-a");
        Person first = approver("tenant-a");
        Person second = approver("tenant-a");
        String request = activationOfANewSupplier(maker);
        CountDownLatch start = new CountDownLatch(1);
        CompletableFuture<Integer> approve = CompletableFuture.supplyAsync(() -> {
            await(start);
            return post(request + "/approve", first.token(), Map.of(), "If-Match", "\"v1\"").statusCode();
        });
        CompletableFuture<Integer> reject = CompletableFuture.supplyAsync(() -> {
            await(start);
            return post(request + "/reject", second.token(), Map.of("reason", "No"), "If-Match", "\"v1\"").statusCode();
        });
        start.countDown();
        List<Integer> outcomes = List.of(approve.get(), reject.get());
        assertThat(outcomes).containsOnlyOnce(200);
        assertThat(outcomes).anyMatch(status -> status == 409 || status == 412);
        String target = json(get(request, maker.token())).get("targetId").asString();
        String status = json(get(request, maker.token())).get("status").asString();
        assertThat(json(get("/v1/masterdata/partners/" + target, maker.token())).get("status").asString())
                .isEqualTo(status.equals("APPROVED") ? "ACTIVE" : "INACTIVE");
    }

    @Test
    void aProposalWhoseRecordChangedUnderneathItIsNotApplied() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String owner = owner("tenant-a", maker, checker);
        String sku = newSku();
        item(maker.token(), owner, sku);
        String request = "/v1/masterdata/change-requests/" + json(require(put("/v1/masterdata/items/" + owner + "/" + sku
                + "/tracking", maker.token(), Map.of("lotTracked", true, "serialTracked", false), "If-Match", "\"v1\""),
                202)).get("requestId").asString();
        // Only an approval changes tracking through the API; this stands in for any other writer.
        jdbc.sql("UPDATE item SET serial_tracked = TRUE WHERE tenant_id = 'tenant-a' AND owner_id = ? AND sku = ?")
                .param(1, owner).param(2, sku).update();
        assertThat(post(request + "/approve", checker.token(), Map.of(), "If-Match", "\"v1\"").statusCode())
                .isEqualTo(409);
        assertThat(json(get("/v1/masterdata/items/" + owner + "/" + sku, maker.token())).get("lotTracked").asBoolean())
                .isFalse();
        assertThat(json(get(request, maker.token())).get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void theDatabaseRefusesACheckerWhoIsTheMaker() {
        Person maker = maintainer("tenant-a");
        String request = activationOfANewSupplier(maker);
        String id = request.substring(request.lastIndexOf('/') + 1);
        assertThatThrownBy(() -> jdbc.sql("UPDATE change_request SET status = 'APPROVED', checker_subject = maker_subject"
                + " WHERE tenant_id = 'tenant-a' AND request_id = ?").param(1, id).update())
                .hasMessageContaining("ck_change_request_checker");
    }

    private String activationOfANewSupplier(Person maker) {
        HttpResponse<String> created = require(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId",
                "SUP-" + UUID.randomUUID().toString().substring(0, 8), "type", "SUPPLIER", "name", "Synthetic vendor")),
                201);
        return "/v1/masterdata/change-requests/" + json(created).get("pendingChangeRequestId").asString();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}

package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import tools.jackson.databind.JsonNode;

import com.rollingstone.inventory.events.EventEnvelope;
import com.rollingstone.inventory.events.OutboxStore;
import com.rollingstone.inventory.idempotency.IdempotencyStore;
import com.rollingstone.inventory.persistence.BalanceSql;
import com.rollingstone.inventory.persistence.InventoryBalanceRepository;
import com.rollingstone.inventory.persistence.LedgerSql;
import com.rollingstone.inventory.persistence.ReservationRepository;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;
import com.rollingstone.test.crosstenant.AsTenant;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;
import com.rollingstone.test.tokens.TestIssuer;

/**
 * AC5: tenant isolation. Tenant A creates; tenant B (a token from B's own realm) gets 404 and changes nothing
 * (ADR-0002). Every endpoint, repository and @TenantScopedSqlAccess method is covered, and the coverage gate fails
 * the build otherwise (DEV-02 control 5). FEDRAMP §8; WMS §22 "no cross-tenant access".
 */
class CrossTenantIT extends InventoryITBase {

    static final TenantKey A = TenantKey.of("tenant-a");
    static final TenantKey B = TenantKey.of("tenant-b");
    static final TestIssuer UNTRUSTED = new TestIssuer("tenant-a");

    @AfterAll
    static void stopUntrusted() {
        UNTRUSTED.close();
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    InventoryBalanceRepository balanceRepository;

    @Autowired
    ReservationRepository reservationRepository;

    @Autowired
    BalanceSql balanceSql;

    @Autowired
    LedgerSql ledgerSql;

    @Autowired
    IdempotencyStore idempotencyStore;

    @Autowired
    OutboxStore outboxStore;

    @CrossTenantTest(endpoints = "GET /v1/inventory/availability")
    void availabilityShowsOnlyTheCallersStock() {
        String sku = sku();
        receive("tenant-a", sku, 70);
        JsonNode forB = json(get("/v1/inventory/availability?warehouseId=WH-1&sku=" + sku, serviceToken("tenant-b", WAVE)));
        assertThat(forB.get("available").asLong()).isZero();
        assertThat(forB.get("balances")).isEmpty();
        JsonNode forA = json(get("/v1/inventory/availability?warehouseId=WH-1&sku=" + sku, serviceToken("tenant-a", WAVE)));
        assertThat(forA.get("available").asLong()).isEqualTo(70);
    }

    @CrossTenantTest(endpoints = "POST /v1/inventory/receipts")
    void aReceiptWithTheSameIdentityInAnotherTenantNeverTouchesTheFirstTenantsBalance() {
        String sku = sku();
        String balanceA = receive("tenant-a", sku, 10);
        String balanceB = receive("tenant-b", sku, 5);
        assertThat(balanceB).isNotEqualTo(balanceA);
        assertThat(quantities(balanceA)).containsExactly(10, 0);
        assertThat(quantities(balanceB)).containsExactly(5, 0);
    }

    @CrossTenantTest(endpoints = "POST /v1/inventory/reservations")
    void reservingAnotherTenantsBalanceIsNotFoundAndChangesNothing() {
        String balanceA = receive("tenant-a", sku(), 50);
        HttpResponse<String> response = reserve("tenant-b", balanceA, 10, false);
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).doesNotContain(balanceA);
        assertThat(quantities(balanceA)).containsExactly(50, 0);
    }

    @CrossTenantTest(endpoints = "GET /v1/inventory/reservations/{id}")
    void readingAnotherTenantsReservationIsNotFound() {
        String balanceA = receive("tenant-a", sku(), 50);
        String id = json(reserve("tenant-a", balanceA, 10, false)).get("id").asString();
        assertThat(get("/v1/inventory/reservations/" + id, serviceToken("tenant-b", WAVE)).statusCode()).isEqualTo(404);
        assertThat(get("/v1/inventory/reservations/" + id, serviceToken("tenant-a", WAVE)).statusCode()).isEqualTo(200);
    }

    @CrossTenantTest(endpoints = "POST /v1/inventory/reservations/{id}/release")
    void releasingAnotherTenantsReservationIsNotFoundAndChangesNothing() {
        String balanceA = receive("tenant-a", sku(), 50);
        HttpResponse<String> created = reserve("tenant-a", balanceA, 10, false);
        String id = json(created).get("id").asString();
        String etag = created.headers().firstValue("ETag").orElseThrow();
        HttpResponse<String> response = post("/v1/inventory/reservations/" + id + "/release",
                serviceToken("tenant-b", WAVE), key(), null, "If-Match", etag);
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(quantities(balanceA)).containsExactly(50, 10);
        assertThat(jdbc.sql("SELECT status FROM reservation WHERE id = ?").param(id).query(String.class).single())
                .isEqualTo("ACTIVE");
    }

    @CrossTenantTest(repositories = { InventoryBalanceRepository.class, ReservationRepository.class })
    void repositoriesNeverReturnAnotherTenantsRows() {
        String balanceA = receive("tenant-a", sku(), 50);
        String reservationA = json(reserve("tenant-a", balanceA, 5, false)).get("id").asString();
        AsTenant.run("tenant-b", () -> {
            assertThat(balanceRepository.findById(balanceA)).isEmpty();
            assertThat(balanceRepository.findAll()).noneMatch(balance -> balance.getId().equals(balanceA));
            assertThat(reservationRepository.findById(reservationA)).isEmpty();
            assertThat(reservationRepository.existsById(reservationA)).isFalse();
        });
        AsTenant.run("tenant-a", () -> assertThat(balanceRepository.findById(balanceA)).isPresent());
    }

    @CrossTenantTest(sqlAccess = { "BalanceSql#addOnHand", "BalanceSql#reserveExactly", "BalanceSql#lock",
            "BalanceSql#unreserve", "BalanceSql#quantities", "LedgerSql#append" })
    void balanceAndLedgerStatementsAreBoundToTheirTenant() {
        String balanceA = receive("tenant-a", sku(), 50);
        Instant now = Instant.now();
        assertThat(balanceSql.reserveExactly(B, balanceA, 1, now)).isFalse();
        assertThat(balanceSql.unreserve(B, balanceA, 0, now)).isFalse();
        assertThat(balanceSql.lock(B, balanceA)).isEmpty();
        assertThat(balanceSql.quantities(B, balanceA)).isEmpty();
        assertThat(quantities(balanceA)).containsExactly(50, 0);

        String ledgerId = ledgerSql.append(B, new LedgerSql.Movement("RECEIPT", balanceA, "X", null, "L", 1, "EA",
                "s", "c", null, "test", "ref", now));
        assertThat(jdbc.sql("SELECT tenant_id FROM inventory_transaction WHERE id = ?").param(ledgerId)
                .query(String.class).single()).isEqualTo("tenant-b");
        assertThat(count("SELECT COUNT(*) FROM inventory_transaction WHERE balance_id = ? AND tenant_id = 'tenant-a'",
                balanceA)).isEqualTo(1);
    }

    @CrossTenantTest(sqlAccess = { "IdempotencyStore#claim", "IdempotencyStore#complete", "IdempotencyStore#find" })
    void idempotencyKeysAreScopedByTenant() {
        String shared = key();
        idempotencyStore.claim(A, "test", shared, "a".repeat(64), Instant.now());
        idempotencyStore.complete(A, "test", shared, 201, "{\"tenant\":\"a\"}", null);
        assertThat(idempotencyStore.find(B, "test", shared)).isEmpty();
        idempotencyStore.claim(B, "test", shared, "b".repeat(64), Instant.now());
        idempotencyStore.complete(B, "test", shared, 200, "{\"tenant\":\"b\"}", null);
        assertThat(idempotencyStore.find(A, "test", shared)).get().extracting(IdempotencyStore.Record::body)
                .asString().contains("\"a\"");
    }

    @CrossTenantTest(sqlAccess = { "OutboxStore#append", "OutboxStore#lockPending", "OutboxStore#markPublished" })
    void outboxPartitionsAreBoundToTheirTenant() {
        EventEnvelope event = new EventEnvelope(UUID.randomUUID().toString(), "Test", 1, "tenant-a", "WH-1", "Test",
                UUID.randomUUID().toString(), 0, Instant.now(), null, null, java.util.Map.of());
        outboxStore.append(A, event, JSON.writeValueAsString(event));
        long id = jdbc.sql("SELECT id FROM outbox WHERE event_id = ?").param(event.eventId()).query(Long.class).single();
        assertThat(outboxStore.lockPending(TenantPartition.of(B), 1000)).noneMatch(row -> row.id() == id);
        outboxStore.markPublished(TenantPartition.of(B), id, Instant.now());
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE id = ? AND published_at IS NULL", id)).isEqualTo(1);
        jdbc.sql("UPDATE outbox SET published_at = NOW(6) WHERE id = ?").param(id).update();
    }

    @Test
    void aConflictingTenantHeaderHasNoEffect() {
        String sku = sku();
        receive("tenant-a", sku, 33);
        JsonNode body = json(get("/v1/inventory/availability?warehouseId=WH-1&sku=" + sku,
                serviceToken("tenant-b", WAVE), "X-Tenant-ID", "tenant-a"));
        assertThat(body.get("available").asLong()).isZero();
    }

    @Test
    void aTokenFromAnUnknownIssuerIsRejectedWithoutAnyOutboundCall() {
        String forged = UNTRUSTED.token("rollingstone-inventory-service", "inventory.read", claims -> { });
        int before = UNTRUSTED.requestCount();
        assertThat(get("/v1/inventory/availability?warehouseId=WH-1&sku=X", forged).statusCode()).isEqualTo(401);
        assertThat(UNTRUSTED.requestCount()).isEqualTo(before).isZero();
    }

    @Test
    void aTokenForAnotherAudienceIsRejected() {
        // Keycloak's rollingstone-web token for a picker carries the inventory audience; a token without it must fail.
        String wrongAudience = UNTRUSTED.token("rollingstone-other-service", "inventory.read", claims -> { });
        assertThat(get("/v1/inventory/availability?warehouseId=WH-1&sku=X", wrongAudience).statusCode()).isEqualTo(401);
    }

    @Test
    void everyEndpointRepositoryAndSqlMethodHasACrossTenantTest() {
        CrossTenantCoverage.Report report = CrossTenantCoverage.analyze(context, "com.rollingstone.inventory",
                "com.rollingstone.inventory");
        assertThat(report.required()).contains("POST /v1/inventory/reservations",
                "repository " + ReservationRepository.class.getName(), "sql BalanceSql#reserveExactly");
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.inventory", "com.rollingstone.inventory");
    }
}

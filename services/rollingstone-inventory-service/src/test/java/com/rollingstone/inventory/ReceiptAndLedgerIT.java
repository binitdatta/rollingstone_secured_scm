package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import tools.jackson.databind.JsonNode;

import com.rollingstone.inventory.persistence.LedgerSql;

/**
 * AC1 (ledger and balance are atomic) and the receipt half of AC3 (a replayed receipt never posts twice).
 * WMS §06 "Movement", §22 "no duplicate movement posting".
 */
class ReceiptAndLedgerIT extends InventoryITBase {

    @MockitoSpyBean
    LedgerSql ledger;

    @AfterEach
    void resetSpy() {
        reset(ledger);
    }

    @Test
    void receiptPostsOneLedgerRowAndUpdatesTheBalanceInTheSameTransaction() {
        String sku = sku();
        HttpResponse<String> response = post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), key(),
                receipt(sku, 40));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        JsonNode body = json(response);
        assertThat(body.get("onHand").asLong()).isEqualTo(40);
        assertThat(body.get("available").asLong()).isEqualTo(40);
        String balanceId = body.get("balanceId").asString();
        assertThat(count("SELECT COUNT(*) FROM inventory_transaction WHERE balance_id = ?", balanceId)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT actor_client FROM inventory_transaction WHERE balance_id = ?").param(balanceId)
                .query(String.class).single()).isEqualTo(INBOUND);

        post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), key(), receipt(sku, 60));
        assertThat(quantities(balanceId)).containsExactly(100, 0);
        assertThat(count("SELECT COUNT(*) FROM inventory_transaction WHERE balance_id = ?", balanceId)).isEqualTo(2);
    }

    @Test
    void aFaultBetweenTheBalanceUpdateAndTheLedgerWriteCommitsNeither() {
        String sku = sku();
        String balanceId = receive("tenant-a", sku, 10);
        doThrow(new IllegalStateException("injected fault")).when(ledger).append(any(), any());

        HttpResponse<String> failed = post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), key(),
                receipt(sku, 25));
        assertThat(failed.statusCode()).isEqualTo(500);
        assertThat(failed.body()).doesNotContain("injected fault");
        assertThat(quantities(balanceId)).containsExactly(10, 0);
        assertThat(count("SELECT COUNT(*) FROM inventory_transaction WHERE balance_id = ?", balanceId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ? AND event_type = 'InventoryReceived'",
                balanceId)).isEqualTo(1);
    }

    @Test
    void aFaultOnTheFirstReceiptLeavesNoBalanceAtAll() {
        String sku = sku();
        doThrow(new IllegalStateException("injected fault")).when(ledger).append(any(), any());
        assertThat(post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), key(), receipt(sku, 5)).statusCode())
                .isEqualTo(500);
        assertThat(count("SELECT COUNT(*) FROM inventory_balance WHERE sku = ?", sku)).isZero();
    }

    @Test
    void aReplayedReceiptNeverPostsTwice() {
        String sku = sku();
        String idempotencyKey = key();
        HttpResponse<String> first = post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), idempotencyKey,
                receipt(sku, 30));
        HttpResponse<String> replay = post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), idempotencyKey,
                receipt(sku, 30));
        assertThat(replay.statusCode()).isEqualTo(first.statusCode()).isEqualTo(201);
        assertThat(json(replay)).isEqualTo(json(first));
        String balanceId = json(first).get("balanceId").asString();
        assertThat(quantities(balanceId)).containsExactly(30, 0);
        assertThat(count("SELECT COUNT(*) FROM inventory_transaction WHERE balance_id = ?", balanceId)).isEqualTo(1);

        HttpResponse<String> conflicting = post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND),
                idempotencyKey, receipt(sku, 31));
        assertThat(conflicting.statusCode()).isEqualTo(409);
        assertThat(quantities(balanceId)).containsExactly(30, 0);
    }

    @Test
    void requestsWithoutAnIdempotencyKeyOrWithInvalidBodiesAreRejected() {
        assertThat(post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), null, receipt(sku(), 1)).statusCode())
                .isEqualTo(400);
        assertThat(post("/v1/inventory/receipts", serviceToken("tenant-a", INBOUND), key(), receipt(sku(), -5))
                .statusCode()).isEqualTo(400);
    }
}

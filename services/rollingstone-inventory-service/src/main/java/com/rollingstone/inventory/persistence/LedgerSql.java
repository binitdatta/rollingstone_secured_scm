package com.rollingstone.inventory.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Appends to the movement ledger. Insert only: the ledger is never updated or deleted (WMS §06).
 *
 * <p>Implements: WMS §06 "Movement"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Append-only ledger insert with explicit tenant")
public class LedgerSql {

    /** One movement (WMS §06 "Movement"): source, destination, quantity, actor/device, reason, time, reference. */
    public record Movement(String type, String balanceId, String sku, String sourceLocationId,
            String destinationLocationId, long quantity, String uom, String actorSubject, String actorClient,
            String device, String reason, String originatingReference, Instant occurredAt) {
    }

    private final JdbcClient jdbc;

    public LedgerSql(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public String append(TenantKey tenant, Movement movement) {
        String id = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO inventory_transaction (id, tenant_id, transaction_type, balance_id, sku, source_location_id,
                    destination_location_id, quantity, uom, actor_subject, actor_client, device, reason,
                    originating_reference, occurred_at)
                VALUES (:id, :tenant, :type, :balance, :sku, :source, :destination, :quantity, :uom, :subject, :client,
                    :device, :reason, :reference, :occurredAt)""")
                .param("id", id)
                .param("tenant", tenant.value())
                .param("type", movement.type())
                .param("balance", movement.balanceId())
                .param("sku", movement.sku())
                .param("source", movement.sourceLocationId())
                .param("destination", movement.destinationLocationId())
                .param("quantity", movement.quantity())
                .param("uom", movement.uom())
                .param("subject", movement.actorSubject())
                .param("client", movement.actorClient())
                .param("device", movement.device())
                .param("reason", movement.reason())
                .param("reference", movement.originatingReference())
                .param("occurredAt", Timestamp.from(movement.occurredAt()))
                .update();
        return id;
    }
}

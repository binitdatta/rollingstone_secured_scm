package com.rollingstone.inventory.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * The quantity-changing statements on {@code inventory_balance}. Each is a single atomic conditional update with an
 * explicit tenant predicate; correctness never depends on a cache or an application lock (WMS §06).
 *
 * <p>Implements: WMS §06 "Reservation", "Concurrency example"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Atomic conditional quantity updates (WMS §06): one statement, tenant predicate")
public class BalanceSql {

    /** Balance identity (WMS §06): empty strings, never NULL, for absent LPN, lot or serial, so the unique key holds. */
    public record Identity(String warehouseId, String ownerId, String sku, String locationId, String lpn, String lot,
            String serialNumber, String disposition, String uom) {
    }

    /** Quantities after a change. */
    public record Quantities(String balanceId, long onHand, long reserved, long version) {

        public long available() {
            return onHand - reserved;
        }
    }

    private final JdbcClient jdbc;

    public BalanceSql(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /** Adds received quantity, creating the balance on first receipt. Returns the balance ID. */
    public String addOnHand(TenantKey tenant, Identity identity, long quantity, Instant now) {
        jdbc.sql("""
                INSERT INTO inventory_balance (id, tenant_id, warehouse_id, owner_id, sku, location_id, lpn, lot, serial_no,
                    disposition, uom, on_hand, reserved, version, created_at, updated_at)
                VALUES (:id, :tenant, :warehouse, :owner, :sku, :location, :lpn, :lot, :serial, :disposition, :uom,
                    :quantity, 0, 0, :now, :now)
                ON DUPLICATE KEY UPDATE on_hand = on_hand + :quantity, version = version + 1, updated_at = :now""")
                .param("id", UUID.randomUUID().toString())
                .param("tenant", tenant.value())
                .param("warehouse", identity.warehouseId())
                .param("owner", identity.ownerId())
                .param("sku", identity.sku())
                .param("location", identity.locationId())
                .param("lpn", identity.lpn())
                .param("lot", identity.lot())
                .param("serial", identity.serialNumber())
                .param("disposition", identity.disposition())
                .param("uom", identity.uom())
                .param("quantity", quantity)
                .param("now", Timestamp.from(now))
                .update();
        return jdbc.sql("""
                SELECT id FROM inventory_balance WHERE tenant_id = :tenant AND warehouse_id = :warehouse
                  AND owner_id = :owner AND sku = :sku AND location_id = :location AND lpn = :lpn AND lot = :lot
                  AND serial_no = :serial AND disposition = :disposition AND uom = :uom""")
                .param("tenant", tenant.value())
                .param("warehouse", identity.warehouseId())
                .param("owner", identity.ownerId())
                .param("sku", identity.sku())
                .param("location", identity.locationId())
                .param("lpn", identity.lpn())
                .param("lot", identity.lot())
                .param("serial", identity.serialNumber())
                .param("disposition", identity.disposition())
                .param("uom", identity.uom())
                .query(String.class).single();
    }

    /** Reserves exactly {@code quantity} if at least that much is available; otherwise changes nothing. */
    public boolean reserveExactly(TenantKey tenant, String balanceId, long quantity, Instant now) {
        return jdbc.sql("""
                UPDATE inventory_balance SET reserved = reserved + :quantity, version = version + 1, updated_at = :now
                WHERE tenant_id = :tenant AND id = :id AND on_hand - reserved >= :quantity""")
                .param("quantity", quantity)
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("id", balanceId)
                .update() == 1;
    }

    /**
     * Locks the balance row for the rest of the transaction (WMS §06 "row locking") and returns its quantities, for
     * partial reservations that must know how much is available.
     */
    public Optional<Quantities> lock(TenantKey tenant, String balanceId) {
        return jdbc.sql("""
                SELECT id, on_hand, reserved, version FROM inventory_balance
                WHERE tenant_id = :tenant AND id = :id FOR UPDATE""")
                .param("tenant", tenant.value())
                .param("id", balanceId)
                .query((rs, n) -> new Quantities(rs.getString("id"), rs.getLong("on_hand"), rs.getLong("reserved"),
                        rs.getLong("version")))
                .optional();
    }

    /** Returns a released reservation's quantity to availability. */
    public boolean unreserve(TenantKey tenant, String balanceId, long quantity, Instant now) {
        return jdbc.sql("""
                UPDATE inventory_balance SET reserved = reserved - :quantity, version = version + 1, updated_at = :now
                WHERE tenant_id = :tenant AND id = :id AND reserved >= :quantity""")
                .param("quantity", quantity)
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("id", balanceId)
                .update() == 1;
    }

    public Optional<Quantities> quantities(TenantKey tenant, String balanceId) {
        return jdbc.sql("SELECT id, on_hand, reserved, version FROM inventory_balance WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenant.value())
                .param("id", balanceId)
                .query((rs, n) -> new Quantities(rs.getString("id"), rs.getLong("on_hand"), rs.getLong("reserved"),
                        rs.getLong("version")))
                .optional();
    }
}

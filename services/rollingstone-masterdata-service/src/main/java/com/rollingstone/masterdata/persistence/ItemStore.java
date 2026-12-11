package com.rollingstone.masterdata.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataTypes.BarcodeType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * The Item aggregate: item, unit-of-measure conversions and barcodes, with optimistic concurrency on the version.
 * Every statement names the tenant (DEV-02 control 3); lists also carry the caller's owner scope (ADR-0006 §4).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §04 "Product master"; WMS §19; DEV-02.
 */
@Component
@TenantScopedSqlAccess(justification = "Master-data persistence: JDBC with an explicit tenant on every statement")
public class ItemStore {

    private static final String COLUMNS = "owner_id, sku, description, base_uom, length_mm, width_mm, height_mm,"
            + " weight_g, cases_per_layer, layers_per_pallet, lot_tracked, serial_tracked, status, version";

    private final JdbcClient jdbc;

    public ItemStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Item> find(TenantKey tenant, String ownerId, String sku) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM item WHERE tenant_id = :tenant AND owner_id = :owner AND sku = :sku")
                .param("tenant", tenant.value())
                .param("owner", ownerId)
                .param("sku", sku)
                .query((row, n) -> item(row, conversions(tenant, ownerId, sku), barcodes(tenant, ownerId, sku)))
                .optional();
    }

    /** The item a barcode names, if any. */
    public Optional<Item> findByBarcode(TenantKey tenant, String barcode) {
        return jdbc.sql("SELECT owner_id, sku FROM item_barcode WHERE tenant_id = :tenant AND barcode = :barcode")
                .param("tenant", tenant.value())
                .param("barcode", barcode)
                .query((row, n) -> new String[] { row.getString("owner_id"), row.getString("sku") })
                .optional()
                .flatMap(key -> find(tenant, key[0], key[1]));
    }

    /**
     * A page of items in the caller's scope, by owner and SKU, without conversions and barcodes.
     *
     * @param afterOwner with {@code afterSku}, the last item of the previous page
     */
    public List<Item> list(TenantKey tenant, String ownerId, Status status, String afterOwner, String afterSku,
            int limit, ScopeFilter scope) {
        ScopeFilter.Predicate owners = scope.ownerPredicate("owner_id");
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM item WHERE tenant_id = :tenant AND "
                + owners.sql());
        if (ownerId != null) {
            sql.append(" AND owner_id = :owner");
        }
        if (status != null) {
            sql.append(" AND status = :status");
        }
        if (afterOwner != null) {
            sql.append(" AND (owner_id > :afterOwner OR (owner_id = :afterOwner AND sku > :afterSku))");
        }
        sql.append(" ORDER BY owner_id, sku LIMIT :limit");
        JdbcClient.StatementSpec statement = jdbc.sql(sql.toString())
                .param("tenant", tenant.value())
                .params(owners.params())
                .param("limit", limit);
        if (ownerId != null) {
            statement = statement.param("owner", ownerId);
        }
        if (status != null) {
            statement = statement.param("status", status.name());
        }
        if (afterOwner != null) {
            statement = statement.param("afterOwner", afterOwner).param("afterSku", afterSku);
        }
        return statement.query((row, n) -> item(row, List.of(), List.of())).list();
    }

    /**
     * Inserts the item at version 1 with its conversions and barcodes.
     *
     * @return false if the owner has an item with this SKU
     * @throws DuplicateKeyException if a barcode names another item already
     */
    public boolean insert(TenantKey tenant, Item item, String by, Instant now) {
        try {
            jdbc.sql("INSERT INTO item (tenant_id, owner_id, sku, description, base_uom, length_mm, width_mm, height_mm,"
                    + " weight_g, cases_per_layer, layers_per_pallet, lot_tracked, serial_tracked, status, version,"
                    + " created_at, updated_at, updated_by) VALUES (:tenant, :owner, :sku, :description, :base, :length,"
                    + " :width, :height, :weight, :ti, :hi, :lot, :serial, :status, 1, :now, :now, :by)")
                    .param("tenant", tenant.value())
                    .param("owner", item.ownerId())
                    .param("sku", item.sku())
                    .param("description", item.description())
                    .param("base", item.baseUom())
                    .param("length", item.dimensions().lengthMm())
                    .param("width", item.dimensions().widthMm())
                    .param("height", item.dimensions().heightMm())
                    .param("weight", item.dimensions().weightG())
                    .param("ti", item.pallet().casesPerLayer())
                    .param("hi", item.pallet().layersPerPallet())
                    .param("lot", item.tracking().lotTracked())
                    .param("serial", item.tracking().serialTracked())
                    .param("status", item.status().name())
                    .param("now", Timestamp.from(now))
                    .param("by", by)
                    .update();
        }
        catch (DuplicateKeyException ex) {
            return false;
        }
        writeChildren(tenant, item);
        return true;
    }

    /**
     * Writes every field, conversions and barcodes included, and moves to the next version if the item is still at
     * {@code expectedVersion}. The base unit of measure never changes.
     *
     * @return false if the version had moved on (412)
     * @throws DuplicateKeyException if a barcode names another item already
     */
    public boolean update(TenantKey tenant, Item item, long expectedVersion, String by, Instant now) {
        int updated = jdbc.sql("UPDATE item SET description = :description, length_mm = :length, width_mm = :width,"
                + " height_mm = :height, weight_g = :weight, cases_per_layer = :ti, layers_per_pallet = :hi,"
                + " lot_tracked = :lot, serial_tracked = :serial, status = :status, version = version + 1,"
                + " updated_at = :now, updated_by = :by"
                + " WHERE tenant_id = :tenant AND owner_id = :owner AND sku = :sku AND version = :expected")
                .param("description", item.description())
                .param("length", item.dimensions().lengthMm())
                .param("width", item.dimensions().widthMm())
                .param("height", item.dimensions().heightMm())
                .param("weight", item.dimensions().weightG())
                .param("ti", item.pallet().casesPerLayer())
                .param("hi", item.pallet().layersPerPallet())
                .param("lot", item.tracking().lotTracked())
                .param("serial", item.tracking().serialTracked())
                .param("status", item.status().name())
                .param("now", Timestamp.from(now))
                .param("by", by)
                .param("tenant", tenant.value())
                .param("owner", item.ownerId())
                .param("sku", item.sku())
                .param("expected", expectedVersion)
                .update();
        if (updated != 1) {
            return false;
        }
        jdbc.sql("DELETE FROM item_barcode WHERE tenant_id = :tenant AND owner_id = :owner AND sku = :sku")
                .param("tenant", tenant.value())
                .param("owner", item.ownerId())
                .param("sku", item.sku())
                .update();
        jdbc.sql("DELETE FROM item_uom WHERE tenant_id = :tenant AND owner_id = :owner AND sku = :sku")
                .param("tenant", tenant.value())
                .param("owner", item.ownerId())
                .param("sku", item.sku())
                .update();
        writeChildren(tenant, item);
        return true;
    }

    private void writeChildren(TenantKey tenant, Item item) {
        for (Item.UomConversion conversion : item.uomConversions()) {
            jdbc.sql("INSERT INTO item_uom (tenant_id, owner_id, sku, uom, base_units)"
                    + " VALUES (:tenant, :owner, :sku, :uom, :units)")
                    .param("tenant", tenant.value())
                    .param("owner", item.ownerId())
                    .param("sku", item.sku())
                    .param("uom", conversion.uom())
                    .param("units", conversion.baseUnits())
                    .update();
        }
        for (Item.Barcode barcode : item.barcodes()) {
            jdbc.sql("INSERT INTO item_barcode (tenant_id, barcode, barcode_type, owner_id, sku, uom)"
                    + " VALUES (:tenant, :barcode, :type, :owner, :sku, :uom)")
                    .param("tenant", tenant.value())
                    .param("barcode", barcode.value())
                    .param("type", barcode.type().name())
                    .param("owner", item.ownerId())
                    .param("sku", item.sku())
                    .param("uom", barcode.uom())
                    .update();
        }
    }

    private List<Item.UomConversion> conversions(TenantKey tenant, String ownerId, String sku) {
        return jdbc.sql("SELECT uom, base_units FROM item_uom WHERE tenant_id = :tenant AND owner_id = :owner"
                + " AND sku = :sku")
                .param("tenant", tenant.value())
                .param("owner", ownerId)
                .param("sku", sku)
                .query((row, n) -> new Item.UomConversion(row.getString("uom"), row.getLong("base_units")))
                .list();
    }

    private List<Item.Barcode> barcodes(TenantKey tenant, String ownerId, String sku) {
        return jdbc.sql("SELECT barcode, barcode_type, uom FROM item_barcode WHERE tenant_id = :tenant"
                + " AND owner_id = :owner AND sku = :sku")
                .param("tenant", tenant.value())
                .param("owner", ownerId)
                .param("sku", sku)
                .query((row, n) -> new Item.Barcode(row.getString("barcode"),
                        BarcodeType.valueOf(row.getString("barcode_type")), row.getString("uom")))
                .list();
    }

    private static Item item(ResultSet row, List<Item.UomConversion> conversions, List<Item.Barcode> barcodes)
            throws SQLException {
        return new Item(row.getString("owner_id"), row.getString("sku"), row.getString("description"),
                row.getString("base_uom"),
                new Item.Dimensions(row.getObject("length_mm", Integer.class), row.getObject("width_mm", Integer.class),
                        row.getObject("height_mm", Integer.class), row.getObject("weight_g", Long.class)),
                new Item.Pallet(row.getObject("cases_per_layer", Integer.class),
                        row.getObject("layers_per_pallet", Integer.class)),
                new Item.Tracking(row.getBoolean("lot_tracked"), row.getBoolean("serial_tracked")), conversions,
                barcodes, Status.valueOf(row.getString("status")), row.getLong("version"));
    }
}

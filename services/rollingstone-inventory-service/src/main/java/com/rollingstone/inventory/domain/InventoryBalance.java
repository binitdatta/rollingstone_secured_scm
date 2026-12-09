package com.rollingstone.inventory.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.Immutable;

import com.rollingstone.tenant.TenantScopedEntity;

/**
 * Balance projection for one balance identity (WMS §06 "Balance identity"). Read through JPA, under the tenant
 * filter; quantities change only through the atomic conditional updates in {@code BalanceSql} (WMS §06
 * "Reservation"), so the entity is immutable to Hibernate.
 *
 * <p>Implements: WMS §06 "Balance identity", "Quantity model"; §18 "Inventory"; DEV-02.
 */
@Entity
@Immutable
@Table(name = "inventory_balance")
public class InventoryBalance extends TenantScopedEntity {

    @Id
    private String id;

    @Column(name = "warehouse_id")
    private String warehouseId;

    @Column(name = "owner_id")
    private String ownerId;

    private String sku;

    @Column(name = "location_id")
    private String locationId;

    private String lpn;

    private String lot;

    @Column(name = "serial_no")
    private String serialNumber;

    private String disposition;

    private String uom;

    @Column(name = "on_hand")
    private long onHand;

    private long reserved;

    @Version
    private long version;

    protected InventoryBalance() {
    }

    public String getId() {
        return id;
    }

    public String getWarehouseId() {
        return warehouseId;
    }

    public String getOwnerId() {
        return ownerId;
    }

    public String getSku() {
        return sku;
    }

    public String getLocationId() {
        return locationId;
    }

    public String getLpn() {
        return lpn;
    }

    public String getLot() {
        return lot;
    }

    public String getSerialNumber() {
        return serialNumber;
    }

    public String getDisposition() {
        return disposition;
    }

    public String getUom() {
        return uom;
    }

    public long getOnHand() {
        return onHand;
    }

    public long getReserved() {
        return reserved;
    }

    /** Available = on-hand minus reserved (WMS §06 "Quantity model"). */
    public long getAvailable() {
        return onHand - reserved;
    }

    public long getVersion() {
        return version;
    }
}

package com.rollingstone.inventory.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import com.rollingstone.tenant.TenantScopedEntity;

/**
 * A reservation of a quantity of one balance for a demand (WMS §06 "Reservation"; §18 "reservation references
 * demand"). Its version is the ETag for If-Match (WMS §19 "Concurrency").
 *
 * <p>Implements: WMS §06 "Reservation", §09 16 and "Compensation", §19 "Concurrency"; DEV-02.
 */
@Entity
@Table(name = "reservation")
public class Reservation extends TenantScopedEntity {

    public enum Status {
        ACTIVE, RELEASED
    }

    @Id
    private String id;

    @Column(name = "balance_id", nullable = false, updatable = false)
    private String balanceId;

    @Column(name = "requested_quantity", nullable = false, updatable = false)
    private long requestedQuantity;

    @Column(name = "reserved_quantity", nullable = false, updatable = false)
    private long reservedQuantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "demand_reference", nullable = false, updatable = false)
    private String demandReference;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Reservation() {
    }

    public Reservation(String balanceId, long requestedQuantity, long reservedQuantity, String demandReference,
            String idempotencyKey, Instant now) {
        this.id = UUID.randomUUID().toString();
        this.balanceId = balanceId;
        this.requestedQuantity = requestedQuantity;
        this.reservedQuantity = reservedQuantity;
        this.status = Status.ACTIVE;
        this.demandReference = demandReference;
        this.idempotencyKey = idempotencyKey;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** @return true if this call released it; false if it was already released (idempotent compensation) */
    public boolean release(Instant now) {
        if (status == Status.RELEASED) {
            return false;
        }
        status = Status.RELEASED;
        updatedAt = now;
        return true;
    }

    public String etag() {
        return "\"v" + version + "\"";
    }

    public String getId() {
        return id;
    }

    public String getBalanceId() {
        return balanceId;
    }

    public long getRequestedQuantity() {
        return requestedQuantity;
    }

    public long getReservedQuantity() {
        return reservedQuantity;
    }

    public long getShortfall() {
        return requestedQuantity - reservedQuantity;
    }

    public Status getStatus() {
        return status;
    }

    public String getDemandReference() {
        return demandReference;
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

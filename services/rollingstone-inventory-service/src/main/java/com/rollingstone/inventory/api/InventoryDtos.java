package com.rollingstone.inventory.api;

import java.time.Instant;
import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Request and response bodies of the v1 inventory API. Validation is part of the request controls (WMS §19); bodies
 * never carry a tenant: the tenant comes from the validated token only (FEDRAMP §8).
 *
 * <p>Implements: WMS §06, §19 "Request controls"; FEDRAMP §8.
 */
public final class InventoryDtos {

    static final String CODE = "[A-Za-z0-9._:-]{1,64}";
    static final String OPTIONAL_CODE = "[A-Za-z0-9._:-]{0,64}";

    private InventoryDtos() {
    }

    /** POST /v1/inventory/receipts. */
    public record ReceiptRequest(
            @NotBlank @Pattern(regexp = CODE) String warehouseId,
            @NotBlank @Pattern(regexp = CODE) String ownerId,
            @NotBlank @Pattern(regexp = CODE) String sku,
            @NotBlank @Pattern(regexp = CODE) String locationId,
            @Pattern(regexp = OPTIONAL_CODE) String lpn,
            @Pattern(regexp = OPTIONAL_CODE) String lot,
            @Pattern(regexp = OPTIONAL_CODE) String serialNumber,
            @NotBlank @Pattern(regexp = "AVAILABLE|QUARANTINE|DAMAGED|HOLD") String disposition,
            @NotBlank @Pattern(regexp = "[A-Z]{1,16}") String uom,
            @Positive long quantity,
            @NotBlank @Size(max = 128) @Pattern(regexp = "[A-Za-z0-9._:/-]+") String reference,
            @Size(max = 255) String reason) {
    }

    public record ReceiptResponse(String transactionId, String balanceId, long received, long onHand, long reserved,
            long available) {
    }

    /** POST /v1/inventory/reservations. */
    public record ReservationRequest(
            @NotBlank @Pattern(regexp = "[0-9a-f-]{36}") String balanceId,
            @Positive long quantity,
            @NotBlank @Size(max = 128) @Pattern(regexp = "[A-Za-z0-9._:/-]+") String demandReference,
            boolean allowPartial) {
    }

    public record ReservationResponse(String id, String balanceId, String status, long requestedQuantity,
            long reservedQuantity, long shortfall, String demandReference, long version, Instant createdAt,
            Instant updatedAt) {
    }

    public record BalanceView(String balanceId, String warehouseId, String ownerId, String sku, String locationId,
            String lpn, String lot, String serialNumber, String disposition, String uom, long onHand, long reserved,
            long available) {
    }

    public record AvailabilityResponse(String warehouseId, String sku, long available, List<BalanceView> balances) {
    }
}

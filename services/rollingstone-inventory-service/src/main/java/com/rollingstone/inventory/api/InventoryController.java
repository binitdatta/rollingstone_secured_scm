package com.rollingstone.inventory.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.inventory.InventoryService;
import com.rollingstone.inventory.api.InventoryDtos.AvailabilityResponse;
import com.rollingstone.inventory.api.InventoryDtos.ReceiptRequest;
import com.rollingstone.inventory.api.InventoryDtos.ReservationRequest;
import com.rollingstone.inventory.domain.Reservation;
import com.rollingstone.inventory.idempotency.IdempotentExecutor;

/**
 * The v1 inventory API. Deny by default: every handler declares its authorization (FEDRAMP §5). Machine scopes
 * stand in for the calling services (rollingstone-inbound-service, rollingstone-wave-planning-service); human
 * roles may only read availability (WMS §16). Facility, zone and owner scopes are not checked in Phase 2 (G8).
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §5.1 "API"; WMS §06, §09 16 and "Compensation", §16, §19;
 * FEDRAMP §5 "Authorization", §8; DEV-02, DEV-03.
 */
@RestController
@Validated
@RequestMapping("/v1/inventory")
public class InventoryController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final InventoryService inventory;
    private final IdempotentExecutor idempotent;

    public InventoryController(InventoryService inventory, IdempotentExecutor idempotent) {
        this.inventory = inventory;
        this.idempotent = idempotent;
    }

    @PostMapping("/receipts")
    @PreAuthorize("hasAuthority('SCOPE_inventory.receive')")
    public ResponseEntity<String> receive(@RequestHeader(name = IDEMPOTENCY_KEY, required = false) String key,
            @Valid @RequestBody ReceiptRequest request) {
        return idempotent.execute("receipt", key, request,
                () -> new IdempotentExecutor.Response(HttpStatus.CREATED, inventory.receive(request, key), null));
    }

    @GetMapping("/availability")
    @PreAuthorize("hasAuthority('SCOPE_inventory.read') or hasAnyRole('inventory-controller', 'network-director',"
            + " 'inbound-supervisor', 'outbound-supervisor')")
    public AvailabilityResponse availability(
            @RequestParam @NotBlank @Pattern(regexp = InventoryDtos.CODE) String warehouseId,
            @RequestParam @NotBlank @Pattern(regexp = InventoryDtos.CODE) String sku) {
        return inventory.availability(warehouseId, sku);
    }

    @PostMapping("/reservations")
    @PreAuthorize("hasAuthority('SCOPE_inventory.reserve')")
    public ResponseEntity<String> reserve(@RequestHeader(name = IDEMPOTENCY_KEY, required = false) String key,
            @Valid @RequestBody ReservationRequest request) {
        return idempotent.execute("reservation", key, request, () -> {
            var reservation = inventory.reserve(request, key);
            return new IdempotentExecutor.Response(HttpStatus.CREATED, reservation, "\"v" + reservation.version() + "\"");
        });
    }

    @GetMapping("/reservations/{id}")
    @PreAuthorize("hasAuthority('SCOPE_inventory.read')")
    public ResponseEntity<InventoryDtos.ReservationResponse> reservation(
            @PathVariable @Pattern(regexp = "[0-9a-f-]{36}") String id) {
        Reservation reservation = inventory.reservation(id);
        return ResponseEntity.ok().eTag(reservation.etag()).body(InventoryService.view(reservation));
    }

    @PostMapping("/reservations/{id}/release")
    @PreAuthorize("hasAuthority('SCOPE_inventory.reserve')")
    public ResponseEntity<String> release(@PathVariable @Pattern(regexp = "[0-9a-f-]{36}") String id,
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String key,
            @RequestHeader(name = "If-Match", required = false) String ifMatch) {
        record ReleaseRequest(String reservationId, String ifMatch) {
        }
        return idempotent.execute("release", key, new ReleaseRequest(id, ifMatch), () -> {
            var released = inventory.release(id, ifMatch);
            return new IdempotentExecutor.Response(HttpStatus.OK, released, "\"v" + released.version() + "\"");
        });
    }
}

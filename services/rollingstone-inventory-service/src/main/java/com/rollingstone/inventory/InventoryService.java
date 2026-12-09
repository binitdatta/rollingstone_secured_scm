package com.rollingstone.inventory;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.Audited;
import com.rollingstone.inventory.api.InventoryDtos.AvailabilityResponse;
import com.rollingstone.inventory.api.InventoryDtos.BalanceView;
import com.rollingstone.inventory.api.InventoryDtos.ReceiptRequest;
import com.rollingstone.inventory.api.InventoryDtos.ReceiptResponse;
import com.rollingstone.inventory.api.InventoryDtos.ReservationRequest;
import com.rollingstone.inventory.api.InventoryDtos.ReservationResponse;
import com.rollingstone.inventory.domain.InventoryBalance;
import com.rollingstone.inventory.domain.InventoryProblems;
import com.rollingstone.inventory.domain.Reservation;
import com.rollingstone.inventory.events.EventEnvelope;
import com.rollingstone.inventory.events.OutboxStore;
import com.rollingstone.inventory.persistence.BalanceSql;
import com.rollingstone.inventory.persistence.InventoryBalanceRepository;
import com.rollingstone.inventory.persistence.LedgerSql;
import com.rollingstone.inventory.persistence.ReservationRepository;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.security.web.CorrelationId;
import com.rollingstone.tenant.TenantContext;
import com.rollingstone.tenant.TenantGuard;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantResourceNotFoundException;

/**
 * Inventory use cases. Each state change runs in one local transaction with its ledger row, balance update, outbox
 * event and audit event (WMS §06, §17; FEDRAMP §10). Every lookup is tenant-scoped, and a resource of another tenant
 * is reported as not found (ADR-0002).
 *
 * <p>Implements: WMS §06 "Quantity model", "Reservation", "Movement", "Concurrency example"; §09 16 and
 * "Compensation"; §17 "Event envelope"; DEV-02; ADR-0002.
 */
@Service
public class InventoryService {

    private final BalanceSql balances;
    private final LedgerSql ledger;
    private final OutboxStore outbox;
    private final InventoryBalanceRepository balanceRepository;
    private final ReservationRepository reservations;
    private final TenantGuard tenantGuard;
    private final JsonMapper json;
    private final Clock clock;

    public InventoryService(BalanceSql balances, LedgerSql ledger, OutboxStore outbox,
            InventoryBalanceRepository balanceRepository, ReservationRepository reservations, TenantGuard tenantGuard,
            JsonMapper json, Clock clock) {
        this.balances = balances;
        this.ledger = ledger;
        this.outbox = outbox;
        this.balanceRepository = balanceRepository;
        this.reservations = reservations;
        this.tenantGuard = tenantGuard;
        this.json = json;
        this.clock = clock;
    }

    /** Posts a receipt: the ledger row and the balance update commit together or not at all (WMS §06; AC1). */
    @Transactional
    @Audited(action = "inventory.receive", resource = "inventory-balance", resourceId = "#result.balanceId()")
    public ReceiptResponse receive(ReceiptRequest request, String causationId) {
        TenantKey tenant = TenantContext.require();
        Instant now = clock.instant();
        BalanceSql.Identity identity = new BalanceSql.Identity(request.warehouseId(), request.ownerId(), request.sku(),
                request.locationId(), blank(request.lpn()), blank(request.lot()), blank(request.serialNumber()),
                request.disposition(), request.uom());
        RollingstonePrincipal caller = caller();
        String balanceId = balances.addOnHand(tenant, identity, request.quantity(), now);
        String transactionId = ledger.append(tenant, new LedgerSql.Movement("RECEIPT", balanceId, request.sku(), null,
                request.locationId(), request.quantity(), request.uom(), caller.subject(), caller.clientId(),
                caller.deviceKeyThumbprint(), request.reason() == null || request.reason().isBlank() ? "receipt"
                        : request.reason(), request.reference(), now));
        BalanceSql.Quantities after = balances.quantities(tenant, balanceId).orElseThrow();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("transactionId", transactionId);
        payload.put("balanceId", balanceId);
        payload.put("warehouseId", request.warehouseId());
        payload.put("ownerId", request.ownerId());
        payload.put("sku", request.sku());
        payload.put("locationId", request.locationId());
        payload.put("quantity", request.quantity());
        payload.put("uom", request.uom());
        payload.put("onHand", after.onHand());
        payload.put("reference", request.reference());
        publish(tenant, EventEnvelope.INVENTORY_RECEIVED, request.warehouseId(), "InventoryBalance", balanceId,
                after.version(), causationId, payload, now);
        return new ReceiptResponse(transactionId, balanceId, request.quantity(), after.onHand(), after.reserved(),
                after.available());
    }

    /** Availability for the caller's tenant only (WMS §06 "Quantity model"). */
    @Transactional(readOnly = true)
    public AvailabilityResponse availability(String warehouseId, String sku) {
        List<BalanceView> views = balanceRepository.findByWarehouseIdAndSkuOrderByLocationIdAscIdAsc(warehouseId, sku)
                .stream().map(tenantGuard::check).map(InventoryService::view).toList();
        long available = views.stream().filter(view -> "AVAILABLE".equals(view.disposition()))
                .mapToLong(BalanceView::available).sum();
        return new AvailabilityResponse(warehouseId, sku, available, views);
    }

    /**
     * Reserves inventory with an atomic conditional update: never more than is available (WMS §06 "Concurrency
     * example"; AC2). With allowPartial, reserves what is available under a row lock and reports the shortfall.
     */
    @Transactional
    @Audited(action = "inventory.reserve", resource = "reservation", resourceId = "#result.id()")
    public ReservationResponse reserve(ReservationRequest request, String idempotencyKey) {
        TenantKey tenant = TenantContext.require();
        Instant now = clock.instant();
        InventoryBalance balance = balanceRepository.findById(request.balanceId()).map(tenantGuard::check)
                .orElseThrow(TenantResourceNotFoundException::new);
        if (!"AVAILABLE".equals(balance.getDisposition())) {
            throw InventoryProblems.insufficientInventory(0, request.quantity());
        }
        long granted;
        if (balances.reserveExactly(tenant, balance.getId(), request.quantity(), now)) {
            granted = request.quantity();
        }
        else {
            BalanceSql.Quantities locked = balances.lock(tenant, balance.getId())
                    .orElseThrow(TenantResourceNotFoundException::new);
            granted = Math.min(request.quantity(), locked.available());
            if (!request.allowPartial() || granted <= 0
                    || !balances.reserveExactly(tenant, balance.getId(), granted, now)) {
                throw InventoryProblems.insufficientInventory(Math.max(locked.available(), 0), request.quantity());
            }
        }
        Reservation reservation = reservations.saveAndFlush(new Reservation(balance.getId(), request.quantity(), granted,
                request.demandReference(), idempotencyKey, now));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reservationId", reservation.getId());
        payload.put("balanceId", balance.getId());
        payload.put("sku", balance.getSku());
        payload.put("requestedQuantity", reservation.getRequestedQuantity());
        payload.put("reservedQuantity", reservation.getReservedQuantity());
        payload.put("shortfall", reservation.getShortfall());
        payload.put("uom", balance.getUom());
        payload.put("demandReference", reservation.getDemandReference());
        publish(tenant, EventEnvelope.INVENTORY_ALLOCATED, balance.getWarehouseId(), "Reservation", reservation.getId(),
                reservation.getVersion(), idempotencyKey, payload, now);
        return view(reservation);
    }

    @Transactional(readOnly = true)
    public Reservation reservation(String id) {
        return reservations.findById(id).map(tenantGuard::check).orElseThrow(TenantResourceNotFoundException::new);
    }

    /**
     * Releases a reservation, returning its quantity to availability (WMS §09 "Compensation"). Requires the current
     * ETag (WMS §19 "Concurrency"); releasing an already released reservation changes nothing.
     */
    @Transactional
    @Audited(action = "inventory.release", resource = "reservation", resourceId = "#result.id()")
    public ReservationResponse release(String id, String ifMatch) {
        TenantKey tenant = TenantContext.require();
        Reservation reservation = reservation(id);
        if (ifMatch == null || ifMatch.isBlank()) {
            throw InventoryProblems.preconditionRequired();
        }
        if (!ifMatch.trim().equals(reservation.etag()) && !ifMatch.trim().equals("W/" + reservation.etag())) {
            throw InventoryProblems.preconditionFailed();
        }
        Instant now = clock.instant();
        if (reservation.release(now)) {
            if (!balances.unreserve(tenant, reservation.getBalanceId(), reservation.getReservedQuantity(), now)) {
                throw new IllegalStateException("Reserved quantity is inconsistent with the reservation");
            }
            reservations.saveAndFlush(reservation);
        }
        return view(reservation);
    }

    public static ReservationResponse view(Reservation reservation) {
        return new ReservationResponse(reservation.getId(), reservation.getBalanceId(), reservation.getStatus().name(),
                reservation.getRequestedQuantity(), reservation.getReservedQuantity(), reservation.getShortfall(),
                reservation.getDemandReference(), reservation.getVersion(), reservation.getCreatedAt(),
                reservation.getUpdatedAt());
    }

    private static BalanceView view(InventoryBalance balance) {
        return new BalanceView(balance.getId(), balance.getWarehouseId(), balance.getOwnerId(), balance.getSku(),
                balance.getLocationId(), balance.getLpn(), balance.getLot(), balance.getSerialNumber(),
                balance.getDisposition(), balance.getUom(), balance.getOnHand(), balance.getReserved(),
                balance.getAvailable());
    }

    private void publish(TenantKey tenant, String type, String facility, String aggregateType, String aggregateId,
            long aggregateVersion, String causationId, Map<String, Object> payload, Instant now) {
        EventEnvelope envelope = new EventEnvelope(UUID.randomUUID().toString(), type, 1, tenant.value(), facility,
                aggregateType, aggregateId, aggregateVersion, now, CorrelationId.current().orElse(null), causationId,
                payload);
        outbox.append(tenant, envelope, json.writeValueAsString(envelope));
    }

    private static RollingstonePrincipal caller() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof RollingstoneAuthenticationToken token) {
            return token.rollingstonePrincipal();
        }
        throw new IllegalStateException("No authenticated caller");
    }

    private static String blank(String value) {
        return value == null ? "" : value;
    }
}

package com.rollingstone.masterdata.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataEvents;
import com.rollingstone.masterdata.domain.MasterDataProblems;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeKind;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeStatus;
import com.rollingstone.masterdata.domain.Partner;
import com.rollingstone.masterdata.persistence.ChangeRequestStore;
import com.rollingstone.masterdata.persistence.ItemStore;
import com.rollingstone.masterdata.persistence.PartnerStore;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.tenant.TenantKey;

/**
 * Writes partners and items with their full-state events (one transaction: the caller's, opened by {@code @Audited}),
 * and records change requests. Shared by direct changes and approved ones; a change made by an approval names its
 * request as the event's causation.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §17; WMS §19 "Concurrency"; ADR-0006 §5.
 */
@Component
class MasterDataWriter {

    private final PartnerStore partners;
    private final ItemStore items;
    private final ChangeRequestStore requests;
    private final DomainEvents events;
    private final Clock clock;

    MasterDataWriter(PartnerStore partners, ItemStore items, ChangeRequestStore requests, DomainEvents events,
            Clock clock) {
        this.partners = partners;
        this.items = items;
        this.requests = requests;
        this.events = events;
        this.clock = clock;
    }

    Partner insert(TenantKey tenant, Partner partner, Actor actor) {
        try {
            if (!partners.insert(tenant, partner, actor.subject(), clock.instant())) {
                throw MasterDataProblems.exists("A partner");
            }
        }
        catch (DuplicateKeyException ex) {
            throw identifierInUse();
        }
        return publish(tenant, partners.find(tenant, partner.partnerId()).orElseThrow(), null);
    }

    Partner update(TenantKey tenant, Partner current, Partner changed, Actor actor, String causationId) {
        try {
            if (!partners.update(tenant, changed, current.version(), actor.subject(), clock.instant())) {
                throw MasterDataProblems.preconditionFailed();
            }
        }
        catch (DuplicateKeyException ex) {
            throw identifierInUse();
        }
        return publish(tenant, partners.find(tenant, current.partnerId()).orElseThrow(), causationId);
    }

    Item insert(TenantKey tenant, Item item, Actor actor) {
        try {
            if (!items.insert(tenant, item, actor.subject(), clock.instant())) {
                throw MasterDataProblems.exists("An item of this owner");
            }
        }
        catch (DuplicateKeyException ex) {
            throw barcodeInUse();
        }
        return publish(tenant, items.find(tenant, item.ownerId(), item.sku()).orElseThrow(), null);
    }

    Item update(TenantKey tenant, Item current, Item changed, Actor actor, String causationId) {
        try {
            if (!items.update(tenant, changed, current.version(), actor.subject(), clock.instant())) {
                throw MasterDataProblems.preconditionFailed();
            }
        }
        catch (DuplicateKeyException ex) {
            throw barcodeInUse();
        }
        return publish(tenant, items.find(tenant, current.ownerId(), current.sku()).orElseThrow(), causationId);
    }

    /** Records a pending change; nothing changes until a different person approves it (ADR-0006 §5). */
    ChangeRequest propose(TenantKey tenant, ChangeKind kind, String targetId, String ownerId, JsonNode before,
            JsonNode after, String reason, Actor actor) {
        if (requests.pendingFor(tenant, kind.target(), targetId).isPresent()) {
            throw MasterDataProblems.pending();
        }
        ChangeRequest request = new ChangeRequest(UUID.randomUUID().toString(), kind, kind.target(), targetId, ownerId,
                before, after, reason, ChangeStatus.PENDING, actor.subject(), actor.type(), clock.instant(), null, null,
                null, null, 1);
        try {
            requests.insert(tenant, request);
        }
        catch (DuplicateKeyException ex) {
            throw MasterDataProblems.pending();
        }
        return requests.find(tenant, request.requestId()).orElseThrow();
    }

    private Partner publish(TenantKey tenant, Partner partner, String causationId) {
        events.append(tenant, MasterDataEvents.PARTNER_CHANGED, null, MasterDataEvents.PARTNER, partner.partnerId(),
                partner.version(), causationId, MasterDataEvents.payload(partner));
        return partner;
    }

    private Item publish(TenantKey tenant, Item item, String causationId) {
        events.append(tenant, MasterDataEvents.ITEM_CHANGED, null, MasterDataEvents.ITEM, item.aggregateId(),
                item.version(), causationId, MasterDataEvents.payload(item));
        return item;
    }

    private static RuntimeException identifierInUse() {
        return MasterDataProblems.conflict("An identifier is used by another partner.");
    }

    private static RuntimeException barcodeInUse() {
        return MasterDataProblems.conflict("A barcode is used by another item.");
    }
}

package com.rollingstone.masterdata.service;

import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.Audited;
import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataProblems;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeKind;
import com.rollingstone.masterdata.domain.MasterDataTypes.PartnerType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;
import com.rollingstone.masterdata.domain.MasterDataTypes.TargetType;
import com.rollingstone.masterdata.domain.Partner;
import com.rollingstone.masterdata.domain.SensitiveValues;
import com.rollingstone.masterdata.persistence.ChangeRequestStore;
import com.rollingstone.masterdata.persistence.ItemStore;
import com.rollingstone.masterdata.persistence.PartnerStore;
import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.policy.ScopedResource;
import com.rollingstone.tenant.TenantKey;

/**
 * Items and business partners of a tenant (WMS §04). Every operation:
 * <ul>
 * <li>is in the caller's tenant, from the validated token (DEV-03), and within their scope (ADR-0006 §4): master data
 * belongs to no facility, so any grant reads it, narrowed by owner; changing it needs a tenant-wide grant ({@code ALL});
 * out of scope is 404;</li>
 * <li>needs If-Match on an existing record (WMS §19 "Concurrency");</li>
 * <li>is audited ({@code @Audited}) and publishes {@code PartnerChanged} or {@code ItemChanged} in the same
 * transaction.</li>
 * </ul>
 * The four sensitive kinds of change (ADR-0006 §5) are only proposed here: they become change requests, and take effect
 * when a different person approves them ({@link ChangeApprovals}). A new supplier, carrier or inventory owner starts
 * INACTIVE with a pending activation (maintainer decision 2026-12-11); a new item's tracking and conversions take
 * effect at once, since it has no stock yet (same decision).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §6 AC8, AC12; WMS §04 "Product master", "Business
 * partners"; WMS §17, §19; ADR-0006 §4, §5; FEDRAMP §11 "Orders and suppliers".
 */
@Service
public class MasterDataAdministration {

    private final PartnerStore partners;
    private final ItemStore items;
    private final ChangeRequestStore requests;
    private final MasterDataWriter writer;
    private final PolicyChecks policy;
    private final SensitiveValues sensitive;

    public MasterDataAdministration(PartnerStore partners, ItemStore items, ChangeRequestStore requests,
            MasterDataWriter writer, PolicyChecks policy, JsonMapper json) {
        this.partners = partners;
        this.items = items;
        this.requests = requests;
        this.writer = writer;
        this.policy = policy;
        this.sensitive = new SensitiveValues(json);
    }

    /** A new partner, and the activation it waits for if it is a supplier, carrier or inventory owner. */
    public record CreatedPartner(Partner partner, ChangeRequest activation) {
    }

    /** A status change: done at once ({@code partner}), or waiting for approval ({@code request}). */
    public record StatusChange(Partner partner, ChangeRequest request) {
    }

    // Business partners

    public List<Partner> partners(TenantKey tenant, PartnerType type, Status status, String after, int limit,
            ScopeFilter scope) {
        return partners.list(tenant, type, status, after, limit, scope);
    }

    /** A partner in the caller's scope; otherwise 404 (ADR-0006 §4). */
    public Partner partner(TenantKey tenant, String partnerId) {
        Partner partner = partners.find(tenant, partnerId).orElseThrow(MasterDataProblems::notFound);
        policy.requireInScope("partner", partnerId, ScopedResource.tenantLevel(partner.scopeOwner()), "read");
        return partner;
    }

    /** The ID of the record's pending change request, if it has one. */
    public Optional<String> pendingChange(TenantKey tenant, TargetType targetType, String targetId) {
        return requests.pendingFor(tenant, targetType, targetId);
    }

    @Audited(action = "masterdata.partner.create", resource = "partner", resourceId = "#draft.partnerId()")
    public CreatedPartner createPartner(TenantKey tenant, Partner draft, String reason, Actor actor) {
        requireChange("partner", draft.partnerId(), ScopedResource.ENTIRE);
        validPartner(draft);
        if (!draft.type().statusNeedsApproval()) {
            return new CreatedPartner(writer.insert(tenant, draft.with(Status.ACTIVE), actor), null);
        }
        Partner created = writer.insert(tenant, draft.with(Status.INACTIVE), actor);
        ChangeRequest activation = writer.propose(tenant, ChangeKind.PARTNER_ACTIVATION, created.partnerId(),
                created.scopeOwner(), sensitive.status(Status.INACTIVE), sensitive.status(Status.ACTIVE), reason, actor);
        return new CreatedPartner(created, activation);
    }

    /** Name, address, time zone and service calendar: not sensitive, so they change at once. */
    @Audited(action = "masterdata.partner.update", resource = "partner", resourceId = "#partnerId")
    public Partner updatePartner(TenantKey tenant, String partnerId, String ifMatch, String name, Partner.Address address,
            String timeZone, List<Partner.ServiceWindow> serviceCalendar, Actor actor) {
        Partner current = currentPartner(tenant, partnerId, ifMatch);
        Partner changed = new Partner(partnerId, current.type(), name, address, timeZone, current.identifiers(),
                serviceCalendar, current.status(), current.version());
        validPartner(changed);
        return writer.update(tenant, current, changed, actor, null);
    }

    @Audited(action = "masterdata.partner.identifiers.propose", resource = "partner", resourceId = "#partnerId")
    public ChangeRequest proposeIdentifiers(TenantKey tenant, String partnerId, String ifMatch,
            List<Partner.Identifier> identifiers, String reason, Actor actor) {
        Partner current = currentPartner(tenant, partnerId, ifMatch);
        validIdentifiers(identifiers);
        for (Partner.Identifier identifier : identifiers) {
            partners.identifiedBy(tenant, identifier.scheme(), identifier.value())
                    .filter(owner -> !owner.equals(partnerId))
                    .ifPresent(other -> {
                        throw MasterDataProblems.conflict("An identifier is used by another partner.");
                    });
        }
        var before = sensitive.of(ChangeKind.PARTNER_IDENTIFIERS, current);
        var after = sensitive.identifiers(identifiers);
        if (before.equals(after)) {
            throw MasterDataProblems.invalid("These are the partner's identifiers already.");
        }
        return writer.propose(tenant, ChangeKind.PARTNER_IDENTIFIERS, partnerId, current.scopeOwner(), before, after,
                reason, actor);
    }

    /**
     * Activates or deactivates a partner: at once for stores and customer destinations; through an approved change
     * request for suppliers, carriers and inventory owners (ADR-0006 §5, item 1).
     */
    @Audited(action = "masterdata.partner.status", resource = "partner", resourceId = "#partnerId")
    public StatusChange changeStatus(TenantKey tenant, String partnerId, String ifMatch, Status status, String reason,
            Actor actor) {
        Partner current = currentPartner(tenant, partnerId, ifMatch);
        if (current.status() == status) {
            throw MasterDataProblems.conflict("The partner is " + status + " already.");
        }
        if (!current.type().statusNeedsApproval()) {
            return new StatusChange(writer.update(tenant, current, current.with(status), actor, null), null);
        }
        ChangeKind kind = status == Status.ACTIVE ? ChangeKind.PARTNER_ACTIVATION : ChangeKind.PARTNER_DEACTIVATION;
        return new StatusChange(null, writer.propose(tenant, kind, partnerId, current.scopeOwner(),
                sensitive.status(current.status()), sensitive.status(status), reason, actor));
    }

    // Items

    public List<Item> items(TenantKey tenant, String ownerId, Status status, String afterOwner, String afterSku,
            int limit, ScopeFilter scope) {
        return items.list(tenant, ownerId, status, afterOwner, afterSku, limit, scope);
    }

    /** An item in the caller's scope; otherwise 404 (ADR-0006 §4). */
    public Item item(TenantKey tenant, String ownerId, String sku) {
        Item item = items.find(tenant, ownerId, sku).orElseThrow(MasterDataProblems::notFound);
        policy.requireInScope("item", item.aggregateId(), ScopedResource.tenantLevel(ownerId), "read");
        return item;
    }

    /** The item a scanned barcode names, in the caller's scope; otherwise 404. */
    public Item itemByBarcode(TenantKey tenant, String barcode) {
        Item item = items.findByBarcode(tenant, barcode).orElseThrow(MasterDataProblems::notFound);
        policy.requireInScope("item", item.aggregateId(), ScopedResource.tenantLevel(item.ownerId()), "read");
        return item;
    }

    /** A new item of an active inventory owner; its tracking and conversions take effect at once. */
    @Audited(action = "masterdata.item.create", resource = "item", resourceId = "#draft.aggregateId()")
    public Item createItem(TenantKey tenant, Item draft, Actor actor) {
        requireChange("item", draft.aggregateId(), draft.ownerId());
        Partner owner = partners.find(tenant, draft.ownerId())
                .filter(partner -> partner.type() == PartnerType.INVENTORY_OWNER)
                .orElseThrow(() -> MasterDataProblems.invalid("ownerId names no inventory owner."));
        if (owner.status() != Status.ACTIVE) {
            throw MasterDataProblems.conflict("The inventory owner is not active; its activation may be waiting for "
                    + "approval.");
        }
        validConversions(draft.baseUom(), draft.uomConversions());
        validBarcodes(draft);
        return writer.insert(tenant, draft, actor);
    }

    /** Description, dimensions, weight, pallet configuration, barcodes and status: not sensitive, so at once. */
    @Audited(action = "masterdata.item.update", resource = "item", resourceId = "#ownerId + '/' + #sku")
    public Item updateItem(TenantKey tenant, String ownerId, String sku, String ifMatch, String description,
            Item.Dimensions dimensions, Item.Pallet pallet, List<Item.Barcode> barcodes, Status status, Actor actor) {
        Item current = currentItem(tenant, ownerId, sku, ifMatch);
        Item changed = new Item(ownerId, sku, description, current.baseUom(), dimensions, pallet, current.tracking(),
                current.uomConversions(), barcodes, status, current.version());
        validBarcodes(changed);
        return writer.update(tenant, current, changed, actor, null);
    }

    @Audited(action = "masterdata.item.tracking.propose", resource = "item", resourceId = "#ownerId + '/' + #sku")
    public ChangeRequest proposeTracking(TenantKey tenant, String ownerId, String sku, String ifMatch,
            Item.Tracking tracking, String reason, Actor actor) {
        Item current = currentItem(tenant, ownerId, sku, ifMatch);
        var before = sensitive.of(ChangeKind.ITEM_TRACKING, current);
        var after = sensitive.of(ChangeKind.ITEM_TRACKING, current.with(tracking));
        if (before.equals(after)) {
            throw MasterDataProblems.invalid("These are the item's tracking requirements already.");
        }
        return writer.propose(tenant, ChangeKind.ITEM_TRACKING, current.aggregateId(), ownerId, before, after, reason,
                actor);
    }

    @Audited(action = "masterdata.item.uom.propose", resource = "item", resourceId = "#ownerId + '/' + #sku")
    public ChangeRequest proposeUomConversions(TenantKey tenant, String ownerId, String sku, String ifMatch,
            List<Item.UomConversion> conversions, String reason, Actor actor) {
        Item current = currentItem(tenant, ownerId, sku, ifMatch);
        validConversions(current.baseUom(), conversions);
        Item proposed = current.with(conversions);
        requireBarcodeUnits(proposed);
        var before = sensitive.of(ChangeKind.ITEM_UOM_CONVERSIONS, current);
        var after = sensitive.of(ChangeKind.ITEM_UOM_CONVERSIONS, proposed);
        if (before.equals(after)) {
            throw MasterDataProblems.invalid("These are the item's conversions already.");
        }
        return writer.propose(tenant, ChangeKind.ITEM_UOM_CONVERSIONS, current.aggregateId(), ownerId, before, after,
                reason, actor);
    }

    // Shared checks

    private Partner currentPartner(TenantKey tenant, String partnerId, String ifMatch) {
        Partner current = partner(tenant, partnerId);
        requireChange("partner", partnerId, ScopedResource.ENTIRE);
        Preconditions.require(current.etag(), ifMatch);
        return current;
    }

    private Item currentItem(TenantKey tenant, String ownerId, String sku, String ifMatch) {
        Item current = item(tenant, ownerId, sku);
        requireChange("item", current.aggregateId(), ownerId);
        Preconditions.require(current.etag(), ifMatch);
        return current;
    }

    /** Changing master data needs a tenant-wide grant, narrowed to the owner if any: 404 otherwise (ADR-0006 §4). */
    private void requireChange(String type, String id, String owner) {
        policy.requireInScope(type, id, ScopedResource.tenantWide(owner), "change");
    }

    private static void validPartner(Partner partner) {
        validIdentifiers(partner.identifiers());
        if (partner.timeZone() != null) {
            try {
                ZoneId.of(partner.timeZone());
            }
            catch (RuntimeException ex) {
                throw MasterDataProblems.invalid("timeZone is not an IANA time zone, e.g. America/Chicago.");
            }
        }
        if (!partner.serviceCalendar().isEmpty() && partner.timeZone() == null) {
            throw MasterDataProblems.invalid("A service calendar needs the partner's timeZone.");
        }
        Set<String> starts = new HashSet<>();
        for (Partner.ServiceWindow window : partner.serviceCalendar()) {
            if (!window.opens().isBefore(window.closes())) {
                throw MasterDataProblems.invalid("A service window opens before it closes.");
            }
            if (!starts.add(window.day() + "@" + window.opens())) {
                throw MasterDataProblems.invalid("Two service windows open on the same day at the same time.");
            }
        }
    }

    private static void validIdentifiers(List<Partner.Identifier> identifiers) {
        Set<String> seen = new HashSet<>();
        for (Partner.Identifier identifier : identifiers) {
            if (!identifier.scheme().accepts(identifier.value())) {
                throw MasterDataProblems.invalid("An identifier is not a valid " + identifier.scheme() + ".");
            }
            if (!seen.add(identifier.scheme() + ":" + identifier.value())) {
                throw MasterDataProblems.invalid("An identifier is listed twice.");
            }
        }
    }

    private static void validConversions(String baseUom, List<Item.UomConversion> conversions) {
        Set<String> seen = new HashSet<>();
        for (Item.UomConversion conversion : conversions) {
            if (conversion.uom().equals(baseUom)) {
                throw MasterDataProblems.invalid("The base unit of measure needs no conversion.");
            }
            if (conversion.baseUnits() < 2) {
                throw MasterDataProblems.invalid("A unit of measure holds at least 2 base units.");
            }
            if (!seen.add(conversion.uom())) {
                throw MasterDataProblems.invalid("A unit of measure is listed twice.");
            }
        }
    }

    private static void validBarcodes(Item item) {
        Set<String> seen = new HashSet<>();
        for (Item.Barcode barcode : item.barcodes()) {
            if (!barcode.type().accepts(barcode.value())) {
                throw MasterDataProblems.invalid("A barcode is not a valid " + barcode.type()
                        + (barcode.type().name().equals("GTIN") ? " (8, 12, 13 or 14 digits with a GS1 check digit)."
                                : "."));
            }
            if (!seen.add(barcode.value())) {
                throw MasterDataProblems.invalid("A barcode is listed twice.");
            }
            if (!item.knows(barcode.uom())) {
                throw MasterDataProblems.invalid("A barcode names a unit of measure the item does not have.");
            }
        }
    }

    private static void requireBarcodeUnits(Item item) {
        for (Item.Barcode barcode : item.barcodes()) {
            if (!item.knows(barcode.uom())) {
                throw MasterDataProblems.conflict("A barcode names a unit of measure this change removes; change the "
                        + "barcodes first.");
            }
        }
    }
}

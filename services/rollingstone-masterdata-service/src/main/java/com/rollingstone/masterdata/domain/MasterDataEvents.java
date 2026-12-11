package com.rollingstone.masterdata.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The master-data context's events (Phase 3a D1; WMS §17 revision R6): full-state "changed" events keyed by aggregate
 * ID, so a consumer (the inventory service, section 7) can rebuild its projection by replaying the stream. Master data
 * belongs to no facility, so the envelope's facility is empty.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §0 D1, §3.4 "Events"; WMS §17.
 */
public final class MasterDataEvents {

    public static final String ITEM_CHANGED = "ItemChanged";
    public static final String PARTNER_CHANGED = "PartnerChanged";
    public static final String ITEM = "Item";
    public static final String PARTNER = "Partner";

    private MasterDataEvents() {
    }

    public static Map<String, Object> payload(Partner partner) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("partnerId", partner.partnerId());
        payload.put("type", partner.type().name());
        payload.put("name", partner.name());
        Partner.Address a = partner.address();
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("line1", a.line1());
        address.put("line2", a.line2());
        address.put("city", a.city());
        address.put("region", a.region());
        address.put("postalCode", a.postalCode());
        address.put("country", a.country());
        payload.put("address", address);
        payload.put("timeZone", partner.timeZone());
        payload.put("identifiers", identifiers(partner));
        payload.put("serviceCalendar", partner.serviceCalendar().stream().map(window -> Map.of("day",
                window.day().name(), "opens", window.opens().toString(), "closes", window.closes().toString())).toList());
        payload.put("status", partner.status().name());
        return payload;
    }

    public static Map<String, Object> payload(Item item) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ownerId", item.ownerId());
        payload.put("sku", item.sku());
        payload.put("description", item.description());
        payload.put("baseUom", item.baseUom());
        payload.put("lengthMm", item.dimensions().lengthMm());
        payload.put("widthMm", item.dimensions().widthMm());
        payload.put("heightMm", item.dimensions().heightMm());
        payload.put("weightG", item.dimensions().weightG());
        payload.put("casesPerLayer", item.pallet().casesPerLayer());
        payload.put("layersPerPallet", item.pallet().layersPerPallet());
        payload.putAll(tracking(item));
        payload.putAll(uomConversions(item));
        payload.put("barcodes", item.barcodes().stream().map(barcode -> Map.of("value", barcode.value(), "type",
                barcode.type().name(), "uom", barcode.uom())).toList());
        payload.put("status", item.status().name());
        return payload;
    }

    /** The values of a partner that only an approved change request changes (identifiers). */
    public static Object identifiers(Partner partner) {
        return partner.identifiers().stream().map(identifier -> Map.of("scheme", identifier.scheme().name(), "value",
                identifier.value())).toList();
    }

    public static Map<String, Object> tracking(Item item) {
        Map<String, Object> tracking = new LinkedHashMap<>();
        tracking.put("lotTracked", item.tracking().lotTracked());
        tracking.put("serialTracked", item.tracking().serialTracked());
        return tracking;
    }

    public static Map<String, Object> uomConversions(Item item) {
        return Map.of("uomConversions", item.uomConversions().stream().map(conversion -> Map.of("uom", conversion.uom(),
                "baseUnits", conversion.baseUnits())).toList());
    }
}

package com.rollingstone.masterdata.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.rollingstone.masterdata.domain.MasterDataTypes.BarcodeType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;

/**
 * The Item aggregate (WMS §04 "Product master"): an item of one inventory owner, with dimensions, weight, case and
 * pallet configuration, lot and serial requirements, unit-of-measure conversions and barcodes. Its version is the ETag
 * (WMS §19) and the aggregate version of {@code ItemChanged}; its aggregate ID is {@code <owner>/<sku>}.
 *
 * <p>Implements: WMS §04 "Product master"; WMS §19 "Concurrency"; ADR-0006 §5.
 */
public record Item(String ownerId, String sku, String description, String baseUom, Dimensions dimensions,
        Pallet pallet, Tracking tracking, List<UomConversion> uomConversions, List<Barcode> barcodes, Status status,
        long version) {

    public Item {
        uomConversions = uomConversions.stream().sorted(Comparator.comparing(UomConversion::uom)).toList();
        barcodes = barcodes.stream().sorted(Comparator.comparing(Barcode::value)).toList();
    }

    /** Of one base unit: millimetres and grams. */
    public record Dimensions(Integer lengthMm, Integer widthMm, Integer heightMm, Long weightG) {

        public static final Dimensions NONE = new Dimensions(null, null, null, null);
    }

    /** Cases per pallet layer (TI) and layers per pallet (HI). */
    public record Pallet(Integer casesPerLayer, Integer layersPerPallet) {

        public static final Pallet NONE = new Pallet(null, null);
    }

    /** Lot and serial requirements; changing them needs approval (ADR-0006 §5, item 3). */
    public record Tracking(boolean lotTracked, boolean serialTracked) {
    }

    /** One {@code uom} holds {@code baseUnits} base units, e.g. CS = 12 EA; changing them needs approval (item 4). */
    public record UomConversion(String uom, long baseUnits) {
    }

    public record Barcode(String value, BarcodeType type, String uom) {
    }

    public String aggregateId() {
        return ownerId + "/" + sku;
    }

    public String etag() {
        return "\"v" + version + "\"";
    }

    /** Whether {@code uom} is the base unit or one of the conversions. */
    public boolean knows(String uom) {
        return baseUom.equals(uom) || uomConversions.stream().anyMatch(conversion -> conversion.uom().equals(uom));
    }

    public Optional<Barcode> barcode(String value) {
        return barcodes.stream().filter(barcode -> barcode.value().equals(value)).findFirst();
    }

    public Item with(Tracking newTracking) {
        return new Item(ownerId, sku, description, baseUom, dimensions, pallet, newTracking, uomConversions, barcodes,
                status, version);
    }

    public Item with(List<UomConversion> newConversions) {
        return new Item(ownerId, sku, description, baseUom, dimensions, pallet, tracking, newConversions, barcodes,
                status, version);
    }
}

package com.rollingstone.masterdata.api;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import tools.jackson.databind.JsonNode;

import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataTypes.BarcodeType;
import com.rollingstone.masterdata.domain.MasterDataTypes.IdentifierScheme;
import com.rollingstone.masterdata.domain.MasterDataTypes.PartnerType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;
import com.rollingstone.masterdata.domain.Partner;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Request and response bodies of the master-data API. Identifiers are letters, digits, '.', '_', ':' and '-'; units of
 * measure are capitals and digits (EA, CS, PL).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §04 "Product master", "Business partners"; WMS §19
 * "Request controls"; ADR-0006 §5.
 */
public final class MasterDataDtos {

    static final String ID = "[A-Za-z0-9._:-]{1,64}";
    static final String UOM = "[A-Z0-9]{1,16}";

    private MasterDataDtos() {
    }

    // Partners

    public record AddressBody(@Size(max = 200) String line1, @Size(max = 200) String line2, @Size(max = 100) String city,
            @Size(max = 100) String region, @Size(max = 20) String postalCode, @Pattern(regexp = "[A-Z]{2}") String country) {

        Partner.Address address() {
            return new Partner.Address(line1, line2, city, region, postalCode, country);
        }

        static AddressBody of(Partner.Address a) {
            return new AddressBody(a.line1(), a.line2(), a.city(), a.region(), a.postalCode(), a.country());
        }
    }

    public record IdentifierBody(@NotNull IdentifierScheme scheme, @NotBlank @Size(max = 64) String value) {

        Partner.Identifier identifier() {
            return new Partner.Identifier(scheme, value);
        }
    }

    /** Times are HH:mm, in the partner's time zone. */
    public record WindowBody(@NotNull DayOfWeek day, @NotNull @JsonFormat(pattern = "HH:mm") LocalTime opens,
            @NotNull @JsonFormat(pattern = "HH:mm") LocalTime closes) {

        Partner.ServiceWindow window() {
            return new Partner.ServiceWindow(day, opens, closes);
        }
    }

    public record CreatePartner(@NotNull @Pattern(regexp = ID) String partnerId, @NotNull PartnerType type,
            @NotBlank @Size(max = 200) String name, @Valid AddressBody address, @Size(max = 64) String timeZone,
            @Size(max = 20) List<@Valid @NotNull IdentifierBody> identifiers,
            @Size(max = 50) List<@Valid @NotNull WindowBody> serviceCalendar, @Size(max = 500) String reason) {

        Partner partner() {
            return new Partner(partnerId, type, name, address == null ? Partner.Address.NONE : address.address(),
                    timeZone, identifiers == null ? List.of() : identifiers.stream().map(IdentifierBody::identifier)
                            .toList(),
                    toWindows(serviceCalendar), Status.INACTIVE, 1);
        }
    }

    public record UpdatePartner(@NotBlank @Size(max = 200) String name, @Valid AddressBody address,
            @Size(max = 64) String timeZone, @Size(max = 50) List<@Valid @NotNull WindowBody> serviceCalendar) {

        Partner.Address addressOrNone() {
            return address == null ? Partner.Address.NONE : address.address();
        }

        List<Partner.ServiceWindow> windowsOrNone() {
            return toWindows(serviceCalendar);
        }
    }

    public record ChangeIdentifiers(@NotNull @Size(max = 20) List<@Valid @NotNull IdentifierBody> identifiers,
            @Size(max = 500) String reason) {
    }

    /** A reason for a status change, an approval or a withdrawal: optional. */
    public record Reason(@Size(max = 500) String reason) {
    }

    /** A rejection says why. */
    public record Rejection(@NotBlank @Size(max = 500) String reason) {
    }

    public record PartnerSummary(String partnerId, PartnerType type, String name, Status status, long version) {

        static PartnerSummary of(Partner p) {
            return new PartnerSummary(p.partnerId(), p.type(), p.name(), p.status(), p.version());
        }
    }

    public record PartnerView(String partnerId, PartnerType type, String name, AddressBody address, String timeZone,
            List<IdentifierBody> identifiers, List<WindowBody> serviceCalendar, Status status, long version,
            String pendingChangeRequestId) {

        static PartnerView of(Partner p, String pending) {
            return new PartnerView(p.partnerId(), p.type(), p.name(), AddressBody.of(p.address()), p.timeZone(),
                    p.identifiers().stream().map(i -> new IdentifierBody(i.scheme(), i.value())).toList(),
                    p.serviceCalendar().stream().map(w -> new WindowBody(w.day(), w.opens(), w.closes())).toList(),
                    p.status(), p.version(), pending);
        }
    }

    public record PartnerPage(List<PartnerSummary> partners, String next) {
    }

    // Items

    public record DimensionsBody(@Positive Integer lengthMm, @Positive Integer widthMm, @Positive Integer heightMm,
            @Positive Long weightG) {

        Item.Dimensions dimensions() {
            return new Item.Dimensions(lengthMm, widthMm, heightMm, weightG);
        }

        static DimensionsBody of(Item.Dimensions d) {
            return new DimensionsBody(d.lengthMm(), d.widthMm(), d.heightMm(), d.weightG());
        }
    }

    public record PalletBody(@Positive Integer casesPerLayer, @Positive Integer layersPerPallet) {

        Item.Pallet pallet() {
            return new Item.Pallet(casesPerLayer, layersPerPallet);
        }

        static PalletBody of(Item.Pallet p) {
            return new PalletBody(p.casesPerLayer(), p.layersPerPallet());
        }
    }

    public record ConversionBody(@NotNull @Pattern(regexp = UOM) String uom, @NotNull @Positive Long baseUnits) {

        Item.UomConversion conversion() {
            return new Item.UomConversion(uom, baseUnits);
        }
    }

    public record BarcodeBody(@NotBlank @Size(max = 64) String value, @NotNull BarcodeType type,
            @NotNull @Pattern(regexp = UOM) String uom) {

        Item.Barcode barcode() {
            return new Item.Barcode(value, type, uom);
        }
    }

    public record CreateItem(@NotNull @Pattern(regexp = ID) String ownerId, @NotNull @Pattern(regexp = ID) String sku,
            @NotBlank @Size(max = 400) String description, @NotNull @Pattern(regexp = UOM) String baseUom,
            @Valid DimensionsBody dimensions, @Valid PalletBody pallet, Boolean lotTracked, Boolean serialTracked,
            @Size(max = 20) List<@Valid @NotNull ConversionBody> uomConversions,
            @Size(max = 50) List<@Valid @NotNull BarcodeBody> barcodes) {

        Item item() {
            return new Item(ownerId, sku, description, baseUom,
                    dimensions == null ? Item.Dimensions.NONE : dimensions.dimensions(),
                    pallet == null ? Item.Pallet.NONE : pallet.pallet(),
                    new Item.Tracking(Boolean.TRUE.equals(lotTracked), Boolean.TRUE.equals(serialTracked)),
                    toConversions(uomConversions), toBarcodes(barcodes), Status.ACTIVE, 1);
        }
    }

    public record UpdateItem(@NotBlank @Size(max = 400) String description, @Valid DimensionsBody dimensions,
            @Valid PalletBody pallet, @Size(max = 50) List<@Valid @NotNull BarcodeBody> barcodes, @NotNull Status status) {

        Item.Dimensions dimensionsOrNone() {
            return dimensions == null ? Item.Dimensions.NONE : dimensions.dimensions();
        }

        Item.Pallet palletOrNone() {
            return pallet == null ? Item.Pallet.NONE : pallet.pallet();
        }

        List<Item.Barcode> barcodeList() {
            return toBarcodes(barcodes);
        }
    }

    public record ChangeTracking(@NotNull Boolean lotTracked, @NotNull Boolean serialTracked,
            @Size(max = 500) String reason) {
    }

    public record ChangeConversions(@NotNull @Size(max = 20) List<@Valid @NotNull ConversionBody> uomConversions,
            @Size(max = 500) String reason) {

        List<Item.UomConversion> conversionList() {
            return toConversions(uomConversions);
        }
    }

    public record ItemSummary(String ownerId, String sku, String description, String baseUom, boolean lotTracked,
            boolean serialTracked, Status status, long version) {

        static ItemSummary of(Item i) {
            return new ItemSummary(i.ownerId(), i.sku(), i.description(), i.baseUom(), i.tracking().lotTracked(),
                    i.tracking().serialTracked(), i.status(), i.version());
        }
    }

    public record ItemView(String ownerId, String sku, String description, String baseUom, DimensionsBody dimensions,
            PalletBody pallet, boolean lotTracked, boolean serialTracked, List<ConversionBody> uomConversions,
            List<BarcodeBody> barcodes, Status status, long version, String pendingChangeRequestId) {

        static ItemView of(Item i, String pending) {
            return new ItemView(i.ownerId(), i.sku(), i.description(), i.baseUom(), DimensionsBody.of(i.dimensions()),
                    PalletBody.of(i.pallet()), i.tracking().lotTracked(), i.tracking().serialTracked(),
                    i.uomConversions().stream().map(c -> new ConversionBody(c.uom(), c.baseUnits())).toList(),
                    i.barcodes().stream().map(b -> new BarcodeBody(b.value(), b.type(), b.uom())).toList(), i.status(),
                    i.version(), pending);
        }
    }

    /** {@code next} is the {@code after} of the next page: {@code <owner>/<sku>}. */
    public record ItemPage(List<ItemSummary> items, String next) {
    }

    // Change requests

    public record ChangeRequestView(String requestId, String kind, String targetType, String targetId, String ownerId,
            JsonNode before, JsonNode after, String makerReason, String status, String maker, String makerActorType,
            Instant madeAt, String checker, String checkerActorType, Instant decidedAt, String decisionReason,
            long version) {

        static ChangeRequestView of(ChangeRequest r) {
            return new ChangeRequestView(r.requestId(), r.kind().name(), r.targetType().name(), r.targetId(), r.ownerId(),
                    r.before(), r.after(), r.makerReason(), r.status().name(), r.makerSubject(), r.makerActorType().name(),
                    r.madeAt(), r.checkerSubject(), r.checkerActorType() == null ? null : r.checkerActorType().name(),
                    r.decidedAt(), r.decisionReason(), r.version());
        }
    }

    private static List<Partner.ServiceWindow> toWindows(List<WindowBody> windows) {
        return windows == null ? List.of() : windows.stream().map(WindowBody::window).toList();
    }

    private static List<Item.UomConversion> toConversions(List<ConversionBody> conversions) {
        return conversions == null ? List.of() : conversions.stream().map(ConversionBody::conversion).toList();
    }

    private static List<Item.Barcode> toBarcodes(List<BarcodeBody> barcodes) {
        return barcodes == null ? List.of() : barcodes.stream().map(BarcodeBody::barcode).toList();
    }
}

package com.rollingstone.masterdata.domain;

import java.util.regex.Pattern;

/**
 * The closed vocabularies of master data (WMS §04 "Product master", "Business partners") and of dual approval
 * (ADR-0006 §5).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §04; ADR-0006 §5.
 */
public final class MasterDataTypes {

    private MasterDataTypes() {
    }

    public enum Status {
        ACTIVE, INACTIVE
    }

    /** WMS §04 "Business partners". */
    public enum PartnerType {
        SUPPLIER, STORE, INVENTORY_OWNER, CARRIER, CUSTOMER_DESTINATION;

        /**
         * Activating or deactivating a supplier, carrier or inventory owner needs a second person's approval
         * (ADR-0006 §5, item 1), and so does creating one, which activates it (maintainer decision 2026-12-11).
         */
        public boolean statusNeedsApproval() {
            return this == SUPPLIER || this == CARRIER || this == INVENTORY_OWNER;
        }
    }

    /** Identifier schemes of a business partner, each with the format it must have. */
    public enum IdentifierScheme {
        /** GS1 Global Location Number: 13 digits with a GS1 check digit. */
        GLN("[0-9]{13}"),
        /** D-U-N-S number: 9 digits. */
        DUNS("[0-9]{9}"),
        /** Standard Carrier Alpha Code: 2 to 4 capital letters. */
        SCAC("[A-Z]{2,4}"),
        /** An EDI interchange ID, e.g. "ZZ:ACMESUPPLY" (qualifier and ID). */
        EDI("[A-Z0-9]{2}:[A-Za-z0-9 ._-]{1,35}"),
        STORE_NUMBER("[A-Za-z0-9-]{1,20}"),
        OTHER("[A-Za-z0-9 ._:/-]{1,64}");

        private final Pattern format;

        IdentifierScheme(String format) {
            this.format = Pattern.compile(format);
        }

        public boolean accepts(String value) {
            return value != null && format.matcher(value).matches() && (this != GLN || Gs1.validCheckDigit(value));
        }
    }

    public enum BarcodeType {
        /** GTIN-8, -12, -13 or -14 with a GS1 check digit. */
        GTIN,
        OTHER;

        public boolean accepts(String value) {
            return this == GTIN ? value != null && value.matches("[0-9]{8}|[0-9]{12,14}") && Gs1.validCheckDigit(value)
                    : value != null && value.matches("[A-Za-z0-9._:/-]{1,64}");
        }
    }

    public enum TargetType {
        PARTNER, ITEM
    }

    /** The four kinds of sensitive change (ADR-0006 §5), activation and deactivation counted apart. */
    public enum ChangeKind {
        PARTNER_ACTIVATION(TargetType.PARTNER),
        PARTNER_DEACTIVATION(TargetType.PARTNER),
        PARTNER_IDENTIFIERS(TargetType.PARTNER),
        ITEM_TRACKING(TargetType.ITEM),
        ITEM_UOM_CONVERSIONS(TargetType.ITEM);

        private final TargetType target;

        ChangeKind(TargetType target) {
            this.target = target;
        }

        public TargetType target() {
            return target;
        }
    }

    public enum ChangeStatus {
        PENDING, APPROVED, REJECTED, WITHDRAWN
    }
}

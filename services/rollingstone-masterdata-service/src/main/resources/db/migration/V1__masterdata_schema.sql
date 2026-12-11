-- rollingstone_masterdata: items and business partners of each tenant, and the dual-approval record of their sensitive
-- changes (MAP row 4; WMS §04 "Product master", "Business partners"; ADR-0006 §5). Every table carries tenant_id, and
-- every statement names it (DEV-02 control 3).
-- Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §04, §18; ADR-0006 §5; FEDRAMP §11; DEV-02

-- A business partner (WMS §04). version is the ETag for If-Match (WMS §19) and the aggregate version of PartnerChanged.
-- Suppliers, carriers and inventory owners become ACTIVE only through an approved change request (ADR-0006 §5).
-- A partner of type INVENTORY_OWNER is what owner scopes name (ADR-0006 §2).
CREATE TABLE business_partner (
    tenant_id      VARCHAR(64)  NOT NULL,
    partner_id     VARCHAR(64)  NOT NULL,
    partner_type   VARCHAR(24)  NOT NULL,
    name           VARCHAR(200) NOT NULL,
    address_line1  VARCHAR(200) NULL,
    address_line2  VARCHAR(200) NULL,
    city           VARCHAR(100) NULL,
    region         VARCHAR(100) NULL,
    postal_code    VARCHAR(20)  NULL,
    country        CHAR(2)      NULL,
    time_zone      VARCHAR(64)  NULL,
    status         VARCHAR(16)  NOT NULL,
    version        BIGINT       NOT NULL,
    created_at     TIMESTAMP(6) NOT NULL,
    updated_at     TIMESTAMP(6) NOT NULL,
    updated_by     VARCHAR(64)  NOT NULL,
    PRIMARY KEY (tenant_id, partner_id),
    KEY ix_partner_type (tenant_id, partner_type, partner_id),
    CONSTRAINT ck_partner_type CHECK (partner_type IN ('SUPPLIER', 'STORE', 'INVENTORY_OWNER', 'CARRIER',
        'CUSTOMER_DESTINATION')),
    CONSTRAINT ck_partner_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- A partner's identifiers (GLN, DUNS, SCAC, EDI, store number): unique per tenant and scheme, so one GLN never names two
-- partners. Changing them needs approval (ADR-0006 §5).
CREATE TABLE partner_identifier (
    tenant_id   VARCHAR(64) NOT NULL,
    partner_id  VARCHAR(64) NOT NULL,
    scheme      VARCHAR(16) NOT NULL,
    value       VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, partner_id, scheme, value),
    UNIQUE KEY uk_partner_identifier (tenant_id, scheme, value),
    CONSTRAINT fk_identifier_partner FOREIGN KEY (tenant_id, partner_id)
        REFERENCES business_partner (tenant_id, partner_id),
    CONSTRAINT ck_identifier_scheme CHECK (scheme IN ('GLN', 'DUNS', 'SCAC', 'EDI', 'STORE_NUMBER', 'OTHER'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- A partner's service calendar: weekly windows in the partner's time zone (receiving hours, pickup windows).
CREATE TABLE partner_service_window (
    tenant_id    VARCHAR(64) NOT NULL,
    partner_id   VARCHAR(64) NOT NULL,
    day_of_week  VARCHAR(9)  NOT NULL,
    opens        TIME        NOT NULL,
    closes       TIME        NOT NULL,
    PRIMARY KEY (tenant_id, partner_id, day_of_week, opens),
    CONSTRAINT fk_window_partner FOREIGN KEY (tenant_id, partner_id) REFERENCES business_partner (tenant_id, partner_id),
    CONSTRAINT ck_window_day CHECK (day_of_week IN ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY',
        'SUNDAY')),
    CONSTRAINT ck_window_order CHECK (opens < closes)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- The Item aggregate: an item of one inventory owner (maintainer decision 2026-12-11), with its unit-of-measure
-- conversions and barcodes. The SKU is unique per tenant and owner. Lot and serial tracking and the conversions change
-- only through an approved change request (ADR-0006 §5); a new item's first values take effect at once.
CREATE TABLE item (
    tenant_id          VARCHAR(64)  NOT NULL,
    owner_id           VARCHAR(64)  NOT NULL,
    sku                VARCHAR(64)  NOT NULL,
    description        VARCHAR(400) NOT NULL,
    base_uom           VARCHAR(16)  NOT NULL,
    length_mm          INT          NULL,
    width_mm           INT          NULL,
    height_mm          INT          NULL,
    weight_g           BIGINT       NULL,
    cases_per_layer    INT          NULL,
    layers_per_pallet  INT          NULL,
    lot_tracked        BOOLEAN      NOT NULL,
    serial_tracked     BOOLEAN      NOT NULL,
    status             VARCHAR(16)  NOT NULL,
    version            BIGINT       NOT NULL,
    created_at         TIMESTAMP(6) NOT NULL,
    updated_at         TIMESTAMP(6) NOT NULL,
    updated_by         VARCHAR(64)  NOT NULL,
    PRIMARY KEY (tenant_id, owner_id, sku),
    CONSTRAINT fk_item_owner FOREIGN KEY (tenant_id, owner_id) REFERENCES business_partner (tenant_id, partner_id),
    CONSTRAINT ck_item_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- How many base units one unit of another measure holds, e.g. CS = 12 EA. The base unit itself has no row.
CREATE TABLE item_uom (
    tenant_id   VARCHAR(64) NOT NULL,
    owner_id    VARCHAR(64) NOT NULL,
    sku         VARCHAR(64) NOT NULL,
    uom         VARCHAR(16) NOT NULL,
    base_units  BIGINT      NOT NULL,
    PRIMARY KEY (tenant_id, owner_id, sku, uom),
    CONSTRAINT fk_uom_item FOREIGN KEY (tenant_id, owner_id, sku) REFERENCES item (tenant_id, owner_id, sku),
    CONSTRAINT ck_uom_base_units CHECK (base_units > 1)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Barcodes (GTINs and others), unique per tenant: a scan names one item and unit of measure.
CREATE TABLE item_barcode (
    tenant_id     VARCHAR(64) NOT NULL,
    barcode       VARCHAR(64) NOT NULL,
    barcode_type  VARCHAR(8)  NOT NULL,
    owner_id      VARCHAR(64) NOT NULL,
    sku           VARCHAR(64) NOT NULL,
    uom           VARCHAR(16) NOT NULL,
    PRIMARY KEY (tenant_id, barcode),
    KEY ix_barcode_item (tenant_id, owner_id, sku),
    CONSTRAINT fk_barcode_item FOREIGN KEY (tenant_id, owner_id, sku) REFERENCES item (tenant_id, owner_id, sku),
    CONSTRAINT ck_barcode_type CHECK (barcode_type IN ('GTIN', 'OTHER'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- The dual-approval record (ADR-0006 §5; FEDRAMP §11): who proposed what (before and after), who decided, and why.
-- At most one pending request per item or partner (uk_change_request_pending). The checker (who approved or rejected)
-- is never the maker: the service checks it, and ck_change_request_checker refuses it here as well. A withdrawal, by
-- the maker, records no checker.
CREATE TABLE change_request (
    tenant_id           VARCHAR(64)  NOT NULL,
    request_id          CHAR(36)     NOT NULL,
    kind                VARCHAR(32)  NOT NULL,
    target_type         VARCHAR(16)  NOT NULL,
    target_id           VARCHAR(160) NOT NULL,
    owner_id            VARCHAR(64)  NULL,
    before_state        JSON         NOT NULL,
    after_state         JSON         NOT NULL,
    maker_reason        VARCHAR(500) NULL,
    status              VARCHAR(16)  NOT NULL,
    maker_subject       VARCHAR(64)  NOT NULL,
    maker_actor_type    VARCHAR(16)  NOT NULL,
    made_at             TIMESTAMP(6) NOT NULL,
    checker_subject     VARCHAR(64)  NULL,
    checker_actor_type  VARCHAR(16)  NULL,
    decided_at          TIMESTAMP(6) NULL,
    decision_reason     VARCHAR(500) NULL,
    version             BIGINT       NOT NULL,
    pending_target      VARCHAR(180) GENERATED ALWAYS AS
        (CASE WHEN status = 'PENDING' THEN CONCAT(target_type, ':', target_id) END) STORED,
    PRIMARY KEY (tenant_id, request_id),
    UNIQUE KEY uk_change_request_pending (tenant_id, pending_target),
    KEY ix_change_request_status (tenant_id, status, made_at),
    KEY ix_change_request_target (tenant_id, target_type, target_id, made_at),
    CONSTRAINT ck_change_request_kind CHECK (kind IN ('PARTNER_ACTIVATION', 'PARTNER_DEACTIVATION',
        'PARTNER_IDENTIFIERS', 'ITEM_TRACKING', 'ITEM_UOM_CONVERSIONS')),
    CONSTRAINT ck_change_request_target CHECK (target_type IN ('PARTNER', 'ITEM')),
    CONSTRAINT ck_change_request_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    CONSTRAINT ck_change_request_checker CHECK (checker_subject IS NULL OR checker_subject <> maker_subject)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Transactional outbox (rollingstone-messaging-starter; WMS §17): ItemChanged (aggregate "<owner>/<sku>") and
-- PartnerChanged (aggregate the partner ID).
CREATE TABLE outbox (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id         VARCHAR(64)  NOT NULL,
    event_id          CHAR(36)     NOT NULL,
    event_type        VARCHAR(64)  NOT NULL,
    aggregate_id      VARCHAR(160) NOT NULL,
    envelope          JSON         NOT NULL,
    occurred_at       TIMESTAMP(6) NOT NULL,
    published_at      TIMESTAMP(6) NULL,
    publish_attempts  INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_outbox_event (event_id),
    KEY ix_outbox_pending (tenant_id, published_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Inbox of consumed events (rollingstone-messaging-starter): duplicates are ignored (WMS §17).
CREATE TABLE inbox (
    consumer      VARCHAR(160) NOT NULL,
    event_id      CHAR(36)     NOT NULL,
    tenant_id     VARCHAR(64)  NOT NULL,
    event_type    VARCHAR(64)  NOT NULL,
    processed_at  TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (consumer, event_id),
    KEY ix_inbox_tenant (tenant_id, processed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Users' scopes, from UserScopeChanged and UserDisabled (rollingstone-policy-starter; ADR-0006 §3).
CREATE TABLE user_scope_projection (
    tenant_id         VARCHAR(64)  NOT NULL,
    aggregate_id      VARCHAR(64)  NOT NULL,
    aggregate_version BIGINT       NOT NULL,
    status            VARCHAR(16)  NOT NULL,
    scopes            JSON         NOT NULL,
    PRIMARY KEY (tenant_id, aggregate_id),
    CONSTRAINT ck_user_scope_projection_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Audit outbox (rollingstone-audit-starter, FEDRAMP §10). tenant_id is NULL only for callers that never authenticated.
CREATE TABLE audit_outbox (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    event_id         CHAR(36)     NOT NULL,
    tenant_id        VARCHAR(64)  NULL,
    occurred_at      TIMESTAMP(6) NOT NULL,
    event_type       VARCHAR(64)  NOT NULL,
    payload          JSON         NOT NULL,
    published_at     TIMESTAMP(6) NULL,
    publish_attempts INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_audit_outbox_event (event_id),
    KEY ix_audit_outbox_pending (tenant_id, published_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- rollingstone_facility: the physical layout of each warehouse (MAP row 3; WMS §04 "Hierarchy", "Location attributes",
-- "Physical zones"). Every table carries tenant_id, and every statement names it (DEV-02 control 3).
-- Aisle, bay and level are coordinates of a location, not records of their own, until a consumer needs attributes on
-- them (Phase 3a §3.3).
-- Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3; WMS §04, §18 "Facility"; DEV-02

-- The Warehouse aggregate: the warehouse with its buildings and zones. version is the ETag for If-Match (WMS §19)
-- and the aggregate version of WarehouseChanged. warehouse_id is the facility identifier that scopes name (ADR-0006).
CREATE TABLE warehouse (
    tenant_id     VARCHAR(64)  NOT NULL,
    warehouse_id  VARCHAR(64)  NOT NULL,
    name          VARCHAR(200) NOT NULL,
    time_zone     VARCHAR(64)  NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    version       BIGINT       NOT NULL,
    created_at    TIMESTAMP(6) NOT NULL,
    updated_at    TIMESTAMP(6) NOT NULL,
    updated_by    VARCHAR(64)  NOT NULL,
    PRIMARY KEY (tenant_id, warehouse_id),
    CONSTRAINT ck_warehouse_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE building (
    tenant_id     VARCHAR(64)  NOT NULL,
    warehouse_id  VARCHAR(64)  NOT NULL,
    code          VARCHAR(32)  NOT NULL,
    name          VARCHAR(200) NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    PRIMARY KEY (tenant_id, warehouse_id, code),
    CONSTRAINT fk_building_warehouse FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouse (tenant_id, warehouse_id),
    CONSTRAINT ck_building_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Zone types are the WMS §04 physical zones. A zone's code is what zone scopes name (ADR-0006).
CREATE TABLE zone (
    tenant_id     VARCHAR(64)  NOT NULL,
    warehouse_id  VARCHAR(64)  NOT NULL,
    code          VARCHAR(32)  NOT NULL,
    building_code VARCHAR(32)  NOT NULL,
    zone_type     VARCHAR(16)  NOT NULL,
    name          VARCHAR(200) NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    PRIMARY KEY (tenant_id, warehouse_id, code),
    CONSTRAINT fk_zone_building FOREIGN KEY (tenant_id, warehouse_id, building_code)
        REFERENCES building (tenant_id, warehouse_id, code),
    CONSTRAINT ck_zone_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    CONSTRAINT ck_zone_type CHECK (zone_type IN ('RECEIVING', 'QC', 'QUARANTINE', 'RESERVE', 'FORWARD_PICK',
        'CROSS_DOCK', 'AUTOMATION', 'PACKING', 'STAGING', 'SHIPPING', 'RETURNS'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- A location is never deleted, only made INACTIVE (Phase 3a §3.3). The code is unique per tenant and warehouse.
CREATE TABLE location (
    tenant_id          VARCHAR(64)  NOT NULL,
    warehouse_id       VARCHAR(64)  NOT NULL,
    code               VARCHAR(64)  NOT NULL,
    zone_code          VARCHAR(32)  NOT NULL,
    aisle              VARCHAR(16)  NULL,
    bay                VARCHAR(16)  NULL,
    level              VARCHAR(16)  NULL,
    capacity_units     INT          NULL,
    length_mm          INT          NULL,
    width_mm           INT          NULL,
    height_mm          INT          NULL,
    max_weight_g       BIGINT       NULL,
    temperature_class  VARCHAR(16)  NOT NULL,
    hazard_class       VARCHAR(16)  NULL,
    pick_sequence      BIGINT       NULL,
    equipment          VARCHAR(255) NOT NULL,
    status             VARCHAR(16)  NOT NULL,
    status_reason      VARCHAR(200) NULL,
    version            BIGINT       NOT NULL,
    created_at         TIMESTAMP(6) NOT NULL,
    updated_at         TIMESTAMP(6) NOT NULL,
    updated_by         VARCHAR(64)  NOT NULL,
    PRIMARY KEY (tenant_id, warehouse_id, code),
    KEY ix_location_zone (tenant_id, warehouse_id, zone_code, pick_sequence),
    CONSTRAINT fk_location_zone FOREIGN KEY (tenant_id, warehouse_id, zone_code)
        REFERENCES zone (tenant_id, warehouse_id, code),
    CONSTRAINT ck_location_status CHECK (status IN ('ACTIVE', 'BLOCKED', 'INACTIVE')),
    CONSTRAINT ck_location_temperature CHECK (temperature_class IN ('AMBIENT', 'CHILLED', 'FROZEN'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Idempotency keys of bulk location generation (WMS §19 "Request controls"): a repeated request returns the first
-- result; the same key with a different request is refused.
CREATE TABLE idempotency_key (
    tenant_id        VARCHAR(64)  NOT NULL,
    idempotency_key  VARCHAR(128) NOT NULL,
    operation        VARCHAR(64)  NOT NULL,
    request_hash     CHAR(64)     NOT NULL,
    response         JSON         NOT NULL,
    created_at       TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (tenant_id, idempotency_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Transactional outbox (rollingstone-messaging-starter; WMS §17): WarehouseChanged, LocationChanged. A location's
-- aggregate ID is "<warehouse>/<code>".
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

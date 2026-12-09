-- rollingstone_inventory schema, owned only by rollingstone-inventory-service (WMS §18; DEV-02 control 4).
-- Applied by Flyway as the migration user; the runtime user has DML only.
-- Every table carries tenant_id; unique keys are tenant-aware (WMS §18). No foreign keys, so the ledger and event
-- tables can be partitioned later (C1).
-- Implements: WMS §06 "Balance identity", "Quantity model", "Reservation", "Movement"; §17 "Event envelope",
-- "Reliability"; §18 "Inventory"; FEDRAMP §10; docs/plan/PHASE-2-FOUNDATION.md §5.1

CREATE TABLE inventory_balance (
    id           CHAR(36)     NOT NULL,
    tenant_id    VARCHAR(64)  NOT NULL,
    warehouse_id VARCHAR(64)  NOT NULL,
    owner_id     VARCHAR(64)  NOT NULL,
    sku          VARCHAR(64)  NOT NULL,
    location_id  VARCHAR(64)  NOT NULL,
    lpn          VARCHAR(64)  NOT NULL DEFAULT '',
    lot          VARCHAR(64)  NOT NULL DEFAULT '',
    serial_no    VARCHAR(64)  NOT NULL DEFAULT '',
    disposition  VARCHAR(32)  NOT NULL,
    uom          VARCHAR(16)  NOT NULL,
    on_hand      BIGINT       NOT NULL DEFAULT 0,
    reserved     BIGINT       NOT NULL DEFAULT 0,
    version      BIGINT       NOT NULL DEFAULT 0,
    created_at   TIMESTAMP(6) NOT NULL,
    updated_at   TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_balance_identity (tenant_id, warehouse_id, owner_id, sku, location_id, lpn, lot, serial_no, disposition, uom),
    KEY ix_balance_sku (tenant_id, warehouse_id, sku),
    CONSTRAINT ck_balance_quantities CHECK (on_hand >= 0 AND reserved >= 0 AND reserved <= on_hand)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Append-only movement ledger: the runtime code only ever inserts.
CREATE TABLE inventory_transaction (
    id                      CHAR(36)     NOT NULL,
    tenant_id               VARCHAR(64)  NOT NULL,
    transaction_type        VARCHAR(32)  NOT NULL,
    balance_id              CHAR(36)     NOT NULL,
    sku                     VARCHAR(64)  NOT NULL,
    source_location_id      VARCHAR(64)  NULL,
    destination_location_id VARCHAR(64)  NULL,
    quantity                BIGINT       NOT NULL,
    uom                     VARCHAR(16)  NOT NULL,
    actor_subject           VARCHAR(255) NOT NULL,
    actor_client            VARCHAR(255) NOT NULL,
    device                  VARCHAR(128) NULL,
    reason                  VARCHAR(255) NOT NULL,
    originating_reference   VARCHAR(128) NOT NULL,
    occurred_at             TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    KEY ix_transaction_balance (tenant_id, balance_id, occurred_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE reservation (
    id                 CHAR(36)     NOT NULL,
    tenant_id          VARCHAR(64)  NOT NULL,
    balance_id         CHAR(36)     NOT NULL,
    requested_quantity BIGINT       NOT NULL,
    reserved_quantity  BIGINT       NOT NULL,
    status             VARCHAR(16)  NOT NULL,
    demand_reference   VARCHAR(128) NOT NULL,
    idempotency_key    VARCHAR(128) NOT NULL,
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMP(6) NOT NULL,
    updated_at         TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_reservation_idempotency (tenant_id, idempotency_key),
    KEY ix_reservation_balance (tenant_id, balance_id, status),
    CONSTRAINT ck_reservation_quantities CHECK (reserved_quantity > 0 AND reserved_quantity <= requested_quantity)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Idempotency-Key records (WMS §06 "Reservation", §19 "Request controls"): written in the same transaction as the
-- change, so a replay returns the original response and a failed request leaves no record.
CREATE TABLE idempotency_record (
    tenant_id       VARCHAR(64)  NOT NULL,
    operation       VARCHAR(64)  NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    CHAR(64)     NOT NULL,
    response_status INT          NULL,
    response_body   MEDIUMTEXT   NULL, -- exact bytes, so a replay is byte-identical (JSON would normalise it)
    response_etag   VARCHAR(64)  NULL,
    created_at      TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (tenant_id, operation, idempotency_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Transactional outbox for domain events with the WMS §17 envelope.
CREATE TABLE outbox (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id         VARCHAR(64)  NOT NULL,
    event_id          CHAR(36)     NOT NULL,
    event_type        VARCHAR(64)  NOT NULL,
    aggregate_id      CHAR(36)     NOT NULL,
    envelope          JSON         NOT NULL,
    occurred_at       TIMESTAMP(6) NOT NULL,
    published_at      TIMESTAMP(6) NULL,
    publish_attempts  INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_outbox_event (event_id),
    KEY ix_outbox_pending (tenant_id, published_at, id)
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

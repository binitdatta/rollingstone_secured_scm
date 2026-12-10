-- rollingstone-tenant-service schema (MAP row 1; WMS §18: one schema per service, no cross-service foreign keys).
-- The tenant key is the tenant's identity everywhere (realm rollingstone-<key>, DEV-03), so it is the primary key here.
-- Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; WMS §14 "Provisioning", §18; DEV-02 control 3; DEV-03

-- A tenant: subscription tier, cell mapping, its realm and its only issuer. The issuer is trusted exactly while the
-- status is ACTIVE, through TenantActivated / TenantSuspended (Phase 3a §2.2).
CREATE TABLE tenant (
    tenant_id     VARCHAR(64)  NOT NULL,
    display_name  VARCHAR(128) NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    tier          VARCHAR(16)  NOT NULL,
    cell          VARCHAR(32)  NOT NULL,
    realm         VARCHAR(80)  NOT NULL,
    issuer        VARCHAR(255) NOT NULL,
    request_hash  CHAR(64)     NOT NULL,
    version       BIGINT       NOT NULL,
    created_at    TIMESTAMP(6) NOT NULL,
    updated_at    TIMESTAMP(6) NOT NULL,
    activated_at  TIMESTAMP(6) NULL,
    suspended_at  TIMESTAMP(6) NULL,
    PRIMARY KEY (tenant_id),
    UNIQUE KEY uk_tenant_realm (realm),
    CONSTRAINT ck_tenant_status CHECK (status IN ('PROVISIONING', 'ACTIVE', 'SUSPENDED', 'FAILED')),
    -- Phase 3a: Standard only (shared cell, logically isolated data; WMS §14 "Tiers").
    CONSTRAINT ck_tenant_tier CHECK (tier IN ('STANDARD'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Feature flags per tenant (WMS §02 "Control plane"). None are defined yet; the portal reads them through GET /v1/tenant.
CREATE TABLE tenant_feature_flag (
    tenant_id   VARCHAR(64)  NOT NULL,
    flag        VARCHAR(64)  NOT NULL,
    enabled     BOOLEAN      NOT NULL,
    updated_at  TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (tenant_id, flag)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- One provisioning attempt (decision D4: a persisted, resumable step machine). A lease stops two requests from running
-- the same attempt at once. realm_removed records whether a failure before activation removed the realm.
CREATE TABLE provisioning_run (
    run_id           CHAR(36)     NOT NULL,
    tenant_id        VARCHAR(64)  NOT NULL,
    attempt          INT          NOT NULL,
    status           VARCHAR(16)  NOT NULL,
    idempotency_key  VARCHAR(128) NOT NULL,
    requested_by     VARCHAR(255) NULL,
    last_error       VARCHAR(255) NULL,
    realm_removed    BOOLEAN      NULL,
    lease_owner      CHAR(36)     NULL,
    lease_until      TIMESTAMP(6) NULL,
    created_at       TIMESTAMP(6) NOT NULL,
    updated_at       TIMESTAMP(6) NOT NULL,
    completed_at     TIMESTAMP(6) NULL,
    PRIMARY KEY (run_id),
    UNIQUE KEY uk_provisioning_run_attempt (tenant_id, attempt),
    CONSTRAINT ck_provisioning_run_status CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- The steps of an attempt, in order. A DONE step is never run again in that attempt.
CREATE TABLE provisioning_step (
    run_id       CHAR(36)     NOT NULL,
    tenant_id    VARCHAR(64)  NOT NULL,
    step         VARCHAR(32)  NOT NULL,
    position     INT          NOT NULL,
    status       VARCHAR(16)  NOT NULL,
    detail       VARCHAR(255) NULL,
    attempts     INT          NOT NULL,
    started_at   TIMESTAMP(6) NOT NULL,
    finished_at  TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (run_id, step),
    KEY ix_provisioning_step_tenant (tenant_id, run_id),
    CONSTRAINT ck_provisioning_step_status CHECK (status IN ('DONE', 'FAILED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Transactional outbox (rollingstone-messaging-starter; WMS §17). The aggregate is the tenant, so its ID is the tenant
-- key (up to 64 characters) rather than a UUID.
CREATE TABLE outbox (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id         VARCHAR(64)  NOT NULL,
    event_id          CHAR(36)     NOT NULL,
    event_type        VARCHAR(64)  NOT NULL,
    aggregate_id      VARCHAR(64)  NOT NULL,
    envelope          JSON         NOT NULL,
    occurred_at       TIMESTAMP(6) NOT NULL,
    published_at      TIMESTAMP(6) NULL,
    publish_attempts  INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_outbox_event (event_id),
    KEY ix_outbox_pending (tenant_id, published_at, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Audit outbox (rollingstone-audit-starter, FEDRAMP §10). tenant_id is NULL for tenant-less callers: platform operators
-- (DEV-12 point 2) and callers that never authenticated. Platform actions name the tenant in the audit resource.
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

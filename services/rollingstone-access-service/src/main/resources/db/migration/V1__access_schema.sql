-- rollingstone_access: scope assignments and user status per tenant (MAP row 2; ADR-0006 §3). Roles live in each
-- tenant's Keycloak realm and are changed only through the Admin API; their changes are in the audit trail.
-- Every table carries tenant_id, and every statement names it (DEV-02 control 3).
-- Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; ADR-0006; WMS §15, §18; FEDRAMP §4, §11; DEV-02

-- One row per user that has ever had scopes set or been disabled. version is the aggregate version of the User
-- aggregate in UserScopeChanged/UserDisabled, and the ETag for If-Match (WMS §19 "Concurrency").
CREATE TABLE user_access (
    tenant_id   VARCHAR(64)  NOT NULL,
    subject     VARCHAR(64)  NOT NULL,
    status      VARCHAR(16)  NOT NULL,
    version     BIGINT       NOT NULL,
    updated_at  TIMESTAMP(6) NOT NULL,
    updated_by  VARCHAR(64)  NOT NULL,
    PRIMARY KEY (tenant_id, subject),
    CONSTRAINT ck_user_access_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- The user's current grants: a facility (warehouse ID) or ALL, optionally narrowed to a zone and an owner.
CREATE TABLE user_scope (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    tenant_id  VARCHAR(64) NOT NULL,
    subject    VARCHAR(64) NOT NULL,
    facility   VARCHAR(64) NOT NULL,
    zone       VARCHAR(64) NULL,
    owner      VARCHAR(64) NULL,
    PRIMARY KEY (id),
    KEY ix_user_scope_user (tenant_id, subject),
    CONSTRAINT fk_user_scope_user FOREIGN KEY (tenant_id, subject) REFERENCES user_access (tenant_id, subject)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Scope change history: every version, who changed it and when (Phase 3a §3.2; FEDRAMP §4 "Account management").
CREATE TABLE user_access_history (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id   VARCHAR(64)  NOT NULL,
    subject     VARCHAR(64)  NOT NULL,
    version     BIGINT       NOT NULL,
    status      VARCHAR(16)  NOT NULL,
    scopes      JSON         NOT NULL,
    change_type VARCHAR(16)  NOT NULL,
    changed_by  VARCHAR(64)  NOT NULL,
    changed_at  TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_access_history_version (tenant_id, subject, version),
    CONSTRAINT ck_user_access_history_change CHECK (change_type IN ('SCOPES', 'DISABLED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- Transactional outbox (rollingstone-messaging-starter; WMS §17): UserScopeChanged, UserDisabled.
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

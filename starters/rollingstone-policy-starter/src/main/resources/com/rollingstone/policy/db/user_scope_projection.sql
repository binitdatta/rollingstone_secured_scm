-- The checking service's own projection of user scopes (ADR-0006 §3), fed by UserScopeChanged and UserDisabled from
-- the access context. Copy into the service's Flyway migrations. aggregate_id is the user's subject in the tenant's
-- realm. Full state per event: scopes is the complete list of grants, status ACTIVE or DISABLED.
CREATE TABLE user_scope_projection (
    tenant_id         VARCHAR(64)  NOT NULL,
    aggregate_id      VARCHAR(64)  NOT NULL,
    aggregate_version BIGINT       NOT NULL,
    status            VARCHAR(16)  NOT NULL,
    scopes            JSON         NOT NULL,
    PRIMARY KEY (tenant_id, aggregate_id),
    CONSTRAINT ck_user_scope_projection_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci

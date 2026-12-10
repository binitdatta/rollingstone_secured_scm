-- Reference DDL for the audit outbox every service includes in its own Flyway migrations (each service owns its
-- schema, WMS §18). Audit events are written here in the same transaction as the business change, then relayed to
-- the rollingstone.audit exchange of the rollingstone-audit vhost, for rollingstone-audit-service (MAP row 24;
-- ADR-0005).
-- tenant_id is NULL only for events of callers that never authenticated (e.g. a 401).
-- Implements: FEDRAMP §10; WMS §15 "Audit"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport"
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

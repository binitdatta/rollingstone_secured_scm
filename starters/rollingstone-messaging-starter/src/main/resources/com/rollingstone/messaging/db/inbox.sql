-- Reference DDL for the inbox of a service that consumes domain events (rollingstone-messaging-starter). One row per
-- consumer queue and event, written in the same transaction as the handler's changes, so a redelivered event is
-- applied once. Rows are kept while the source stream can still replay the event (ADR-0005 §3).
-- Implements: WMS §17 "Reliability" ("inbox/deduplication"); DEV-02 control 3
CREATE TABLE inbox (
    consumer      VARCHAR(160) NOT NULL,
    event_id      CHAR(36)     NOT NULL,
    tenant_id     VARCHAR(64)  NOT NULL,
    event_type    VARCHAR(64)  NOT NULL,
    processed_at  TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (consumer, event_id),
    KEY ix_inbox_tenant (tenant_id, processed_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

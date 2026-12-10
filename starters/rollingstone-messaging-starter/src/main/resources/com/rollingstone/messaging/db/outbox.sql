-- Reference DDL for the transactional outbox of a service that publishes domain events (rollingstone-messaging-starter).
-- Each service includes it in its own Flyway migrations (each service owns its schema, WMS §18). Events are written
-- in the business transaction and relayed to the rollingstone.<context>.events exchange (ADR-0005).
-- Implements: WMS §17 "Event envelope", "Reliability"; DEV-02 control 3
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

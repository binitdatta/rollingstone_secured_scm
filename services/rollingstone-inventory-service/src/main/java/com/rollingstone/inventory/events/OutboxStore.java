package com.rollingstone.inventory.events;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * The transactional outbox (WMS §17 "Reliability"): events are inserted in the business transaction and relayed
 * afterwards, one tenant partition at a time.
 *
 * <p>Implements: WMS §17 "Reliability"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Outbox insert and relay: explicit tenant on every statement")
public class OutboxStore {

    /** A pending outbox row. */
    public record Pending(long id, String eventId, String eventType, String aggregateId, String envelope) {
    }

    private final JdbcClient jdbc;

    public OutboxStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public void append(TenantKey tenant, EventEnvelope envelope, String json) {
        jdbc.sql("""
                INSERT INTO outbox (tenant_id, event_id, event_type, aggregate_id, envelope, occurred_at)
                VALUES (:tenant, :eventId, :type, :aggregate, :envelope, :occurredAt)""")
                .param("tenant", tenant.value())
                .param("eventId", envelope.eventId())
                .param("type", envelope.eventType())
                .param("aggregate", envelope.aggregateId())
                .param("envelope", json)
                .param("occurredAt", Timestamp.from(envelope.occurredAt()))
                .update();
    }

    /** Locks up to {@code limit} pending events of one tenant; call inside a transaction. */
    public List<Pending> lockPending(TenantPartition partition, int limit) {
        return jdbc.sql("""
                SELECT id, event_id, event_type, aggregate_id, envelope FROM outbox
                WHERE tenant_id = :tenant AND published_at IS NULL
                ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED""")
                .param("tenant", partition.tenantIdOrNull())
                .param("limit", limit)
                .query((rs, n) -> new Pending(rs.getLong("id"), rs.getString("event_id"), rs.getString("event_type"),
                        rs.getString("aggregate_id"), rs.getString("envelope")))
                .list();
    }

    public void markPublished(TenantPartition partition, long id, Instant publishedAt) {
        jdbc.sql("""
                UPDATE outbox SET published_at = :now, publish_attempts = publish_attempts + 1
                WHERE tenant_id = :tenant AND id = :id""")
                .param("now", Timestamp.from(publishedAt))
                .param("tenant", partition.tenantIdOrNull())
                .param("id", id)
                .update();
    }
}

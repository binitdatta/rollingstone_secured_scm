package com.rollingstone.messaging.outbox;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * The transactional outbox (WMS §17 "Reliability"): events are inserted in the business transaction and relayed
 * afterwards, one tenant partition at a time. Table: {@code com/rollingstone/messaging/db/outbox.sql}.
 *
 * <p>Implements: WMS §17 "Reliability"; DEV-02 control 3.
 */
@com.rollingstone.tenant.TenantScopedSqlAccess(justification = "Outbox insert and relay: explicit tenant on every statement")
public class OutboxStore {

    /** A pending outbox row. */
    public record Pending(long id, String eventId, String eventType, String aggregateId, String envelope) {
    }

    private final JdbcClient jdbc;

    public OutboxStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public void append(TenantKey tenant, String eventId, String eventType, String aggregateId, String envelope,
            Instant occurredAt) {
        jdbc.sql("""
                INSERT INTO outbox (tenant_id, event_id, event_type, aggregate_id, envelope, occurred_at)
                VALUES (:tenant, :eventId, :type, :aggregate, :envelope, :occurredAt)""")
                .param("tenant", tenant.value())
                .param("eventId", eventId)
                .param("type", eventType)
                .param("aggregate", aggregateId)
                .param("envelope", envelope)
                .param("occurredAt", Timestamp.from(occurredAt))
                .update();
    }

    /** Locks up to {@code limit} pending events of one tenant, oldest first; call inside a transaction. */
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

    public Optional<Instant> oldestPending(TenantPartition partition) {
        return jdbc.sql("SELECT MIN(occurred_at) FROM outbox WHERE tenant_id = :tenant AND published_at IS NULL")
                .param("tenant", partition.tenantIdOrNull())
                .query((rs, n) -> Optional.ofNullable(rs.getTimestamp(1)).map(Timestamp::toInstant))
                .single();
    }

    public long countPending(TenantPartition partition) {
        return jdbc.sql("SELECT COUNT(*) FROM outbox WHERE tenant_id = :tenant AND published_at IS NULL")
                .param("tenant", partition.tenantIdOrNull())
                .query(Long.class)
                .single();
    }
}

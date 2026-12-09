package com.rollingstone.audit.relay;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.rollingstone.tenant.TenantPartition;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Outbox queries for the relay. Every statement carries an explicit tenant predicate ({@code <=>} so the
 * unauthenticated partition matches NULL).
 *
 * <p>Implements: DEV-02 control 3; FEDRAMP §10; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport".
 */
@TenantScopedSqlAccess(justification = "Platform audit relay: one explicit tenant partition per statement")
public class AuditOutboxStore {

    /** A pending outbox row. */
    public record Pending(long id, String eventId, String payload) {
    }

    private final JdbcClient jdbc;

    public AuditOutboxStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /** Locks up to {@code limit} pending rows; must run inside a transaction. */
    public List<Pending> lockPending(TenantPartition partition, int limit) {
        return jdbc.sql("""
                SELECT id, event_id, payload FROM audit_outbox
                WHERE tenant_id <=> :tenantId AND published_at IS NULL
                ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED""")
                .param("tenantId", partition.tenantIdOrNull())
                .param("limit", limit)
                .query((rs, n) -> new Pending(rs.getLong("id"), rs.getString("event_id"), rs.getString("payload")))
                .list();
    }

    public void markPublished(TenantPartition partition, long id, Instant publishedAt) {
        jdbc.sql("""
                UPDATE audit_outbox SET published_at = :now, publish_attempts = publish_attempts + 1
                WHERE id = :id AND tenant_id <=> :tenantId""")
                .param("now", Timestamp.from(publishedAt))
                .param("id", id)
                .param("tenantId", partition.tenantIdOrNull())
                .update();
    }

    public Optional<Instant> oldestPending(TenantPartition partition) {
        return jdbc.sql("SELECT MIN(occurred_at) FROM audit_outbox WHERE tenant_id <=> :tenantId AND published_at IS NULL")
                .param("tenantId", partition.tenantIdOrNull())
                .query(Timestamp.class).optional().map(Timestamp::toInstant);
    }

    public long countPending(TenantPartition partition) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id <=> :tenantId AND published_at IS NULL")
                .param("tenantId", partition.tenantIdOrNull()).query(Long.class).single();
    }
}

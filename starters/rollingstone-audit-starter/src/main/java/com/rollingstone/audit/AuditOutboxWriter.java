package com.rollingstone.audit;

import java.sql.Timestamp;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.tenant.TenantPartition;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Inserts audit events into the service's {@code audit_outbox} table, joining the caller's transaction. The tenant
 * partition is explicit: events of callers that never authenticated use the unauthenticated partition.
 *
 * <p>Implements: FEDRAMP §10; DEV-02 control 3; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport".
 */
@TenantScopedSqlAccess(justification = "Audit outbox insert: written for authenticated and unauthenticated callers")
public class AuditOutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AuditOutboxWriter(DataSource dataSource, JsonMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    public void write(TenantPartition partition, AuditEvent event) {
        if (partition.tenantIdOrNull() != null && !partition.tenantIdOrNull().equals(event.tenant())) {
            throw new IllegalArgumentException("Audit event tenant does not match its partition");
        }
        jdbc.sql("""
                INSERT INTO audit_outbox (event_id, tenant_id, occurred_at, event_type, payload)
                VALUES (:eventId, :tenantId, :occurredAt, :eventType, :payload)""")
                .param("eventId", event.eventId().toString())
                .param("tenantId", partition.tenantIdOrNull())
                .param("occurredAt", Timestamp.from(event.timestamp()))
                .param("eventType", event.eventType())
                .param("payload", json.writeValueAsString(event))
                .update();
    }
}

package com.rollingstone.messaging.inbox;

import java.sql.Timestamp;
import java.time.Instant;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * The inbox (WMS §17 "inbox/deduplication"): one row per consumer queue and event ID, written in the same transaction
 * as the handler's changes. Table: {@code com/rollingstone/messaging/db/inbox.sql}.
 *
 * <p>Implements: WMS §17 "Reliability"; DEV-02 control 3.
 */
@TenantScopedSqlAccess(justification = "Inbox: explicit tenant on every statement")
public class InboxStore {

    private final JdbcClient jdbc;

    public InboxStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /** @return {@code true} the first time this consumer sees the event; {@code false} for a duplicate */
    public boolean recordFirstDelivery(TenantKey tenant, String consumer, String eventId, String eventType,
            Instant now) {
        try {
            jdbc.sql("""
                    INSERT INTO inbox (consumer, event_id, tenant_id, event_type, processed_at)
                    VALUES (:consumer, :eventId, :tenant, :type, :now)""")
                    .param("consumer", consumer)
                    .param("eventId", eventId)
                    .param("tenant", tenant.value())
                    .param("type", eventType)
                    .param("now", Timestamp.from(now))
                    .update();
            return true;
        }
        catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    public boolean contains(TenantKey tenant, String consumer, String eventId) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM inbox WHERE tenant_id = :tenant AND consumer = :consumer AND event_id = :eventId""")
                .param("tenant", tenant.value())
                .param("consumer", consumer)
                .param("eventId", eventId)
                .query(Long.class)
                .single() > 0;
    }
}

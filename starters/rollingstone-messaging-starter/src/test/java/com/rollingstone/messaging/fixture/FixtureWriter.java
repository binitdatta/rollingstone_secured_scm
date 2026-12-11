package com.rollingstone.messaging.fixture;

import java.util.Map;

import org.springframework.stereotype.Service;
import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.tenant.TenantKey;

/**
 * Fixture business transaction that writes one event. A service writes events in its request's transaction; the
 * fixture has no request and no tenant context, so it uses a plain JDBC transaction (a JPA one would fail closed).
 */
@Service
public class FixtureWriter {

    private final DomainEvents events;
    private final TransactionTemplate transaction;

    public FixtureWriter(DomainEvents events, DataSource dataSource) {
        this.events = events;
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public EventEnvelope write(TenantKey tenant, String type, String aggregateId, long version, String name) {
        return transaction.execute(status -> events.append(tenant, type, "WH-1", "Fixture", aggregateId, version, null,
                Map.of("name", name)));
    }

    /** Several aggregates' events in one transaction, through the batch path. */
    public java.util.List<EventEnvelope> writeAll(TenantKey tenant, String type, java.util.List<String> aggregateIds,
            String name) {
        return transaction.execute(status -> events.appendAll(tenant, type, "Fixture", null, aggregateIds.stream()
                .map(id -> new DomainEvents.Change("WH-1", id, 1, Map.of("name", name))).toList()));
    }
}

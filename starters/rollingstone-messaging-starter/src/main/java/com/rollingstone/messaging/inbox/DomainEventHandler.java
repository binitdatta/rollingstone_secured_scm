package com.rollingstone.messaging.inbox;

import java.util.Set;

import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.tenant.TenantKey;

/**
 * Applies events from another bounded context to state this service owns, typically a projection (WMS §03: reads
 * go through events and projections the consumer owns).
 *
 * <p>The starter calls {@link #handle} only after the event passed every check (exchange, publisher, tenant), and at
 * most once per event ID: the inbox row and the handler's writes commit in one JDBC transaction. The handler must
 * therefore:
 * <ul>
 * <li>write with plain JDBC on the service's data source, with the given tenant on every statement
 * ({@code @TenantScopedSqlAccess}; there is no request, so no Hibernate tenant filter);</li>
 * <li>throw to have the event retried; after the queue's delivery limit it goes to the dead-letter queue.</li>
 * </ul>
 *
 * <p>Implements: WMS §17 "Reliability"; FEDRAMP §8 "Messaging"; ADR-0005 §3.
 */
public interface DomainEventHandler {

    /** The context whose events this handler reads, e.g. {@code facility}. */
    String sourceContext();

    /** The event types it applies; other types on the queue are acknowledged and ignored. */
    Set<String> eventTypes();

    /**
     * @param tenant the event's tenant, validated against the tenant registry
     * @param event the event
     */
    void handle(TenantKey tenant, EventEnvelope event);
}

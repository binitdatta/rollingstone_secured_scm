package com.rollingstone.messaging.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.security.web.CorrelationId;
import com.rollingstone.tenant.TenantKey;

/**
 * Writes a domain event to the outbox, inside the caller's business transaction (WMS §17 "Reliability"): the event
 * exists exactly when the state change it describes was committed. Calling it outside a transaction is a bug and
 * fails, because the event could otherwise be published for a change that rolled back.
 *
 * <p>Implements: WMS §17 "Event envelope", "Reliability"; FEDRAMP §8 (tenant on every event); ADR-0005 §4.
 */
public class DomainEvents {

    private final OutboxStore outbox;
    private final JsonMapper json;
    private final Clock clock;
    private final String context;

    public DomainEvents(OutboxStore outbox, JsonMapper json, Clock clock, String context) {
        this.outbox = outbox;
        this.json = json;
        this.clock = clock;
        this.context = context;
    }

    /**
     * Appends one event.
     *
     * @param tenant the tenant whose data changed; from the validated token or a validated event, never request data
     * @param eventType a WMS §17 event type, e.g. {@code InventoryReceived}
     * @param facility the warehouse, or {@code null} for tenant-wide aggregates
     * @param aggregateType the aggregate's type, e.g. {@code InventoryBalance}
     * @param aggregateId the aggregate's ID
     * @param aggregateVersion the aggregate's version after the change; consumers ignore older versions
     * @param causationId the ID of the command or event that caused this one
     * @param payload the event data; serialized as JSON
     * @return the envelope written
     */
    public EventEnvelope append(TenantKey tenant, String eventType, String facility, String aggregateType,
            String aggregateId, long aggregateVersion, String causationId, Object payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Domain events are written in the business transaction (WMS §17); "
                    + "no transaction is active");
        }
        if (context == null) {
            throw new IllegalStateException("rollingstone.messaging.context is not set: this service publishes no events");
        }
        if (!EventEnvelope.EVENT_TYPE.matcher(eventType).matches()) {
            throw new IllegalArgumentException("Invalid event type: " + eventType);
        }
        Instant now = clock.instant();
        EventEnvelope envelope = new EventEnvelope(UUID.randomUUID().toString(), eventType, 1, tenant.value(), facility,
                aggregateType, aggregateId, aggregateVersion, now, CorrelationId.current().orElse(null), causationId,
                json.valueToTree(payload));
        outbox.append(tenant, envelope.eventId(), eventType, aggregateId, json.writeValueAsString(envelope), now);
        return envelope;
    }
}

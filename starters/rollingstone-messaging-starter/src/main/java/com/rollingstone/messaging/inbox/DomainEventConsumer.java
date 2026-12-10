package com.rollingstone.messaging.inbox;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageListener;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.messaging.MessagingNames;
import com.rollingstone.messaging.inbox.RejectedEvent.Reason;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.tenant.TenantKey;

/**
 * Receives one source context's events from this service's queue and applies them at most once.
 *
 * <p><b>Checks before any work</b> (FEDRAMP §8 "validate tenant on consumption"): the {@link InboundEnvelopes}
 * checks of exchange, publisher, envelope and tenant agreement, then that the tenant is registered and trusted (the
 * tenant registry, DEV-03).
 * A message that fails a check is rejected without requeue, so it moves to the dead-letter queue, and an audit event
 * records the refusal with its reason. If that audit write fails, the message is requeued instead, so a refusal is
 * never left unrecorded (FEDRAMP §10).
 *
 * <p><b>Applying:</b> the inbox row and the handlers' writes commit in one JDBC transaction, so a redelivered event
 * is skipped. A handler failure rolls both back and the broker redelivers the message, up to the queue's delivery
 * limit, after which it is dead-lettered.
 *
 * <p>Implements: WMS §17 "Reliability"; FEDRAMP §8 "Messaging", §10; ADR-0005 §3; DEV-02 control 3; DEV-08.
 */
public class DomainEventConsumer implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(DomainEventConsumer.class);

    private final String sourceContext;
    private final String queue;
    private final Map<String, List<DomainEventHandler>> handlersByType;
    private final InboxStore inbox;
    private final TransactionTemplate transaction;
    private final TrustedIssuerRegistry tenants;
    private final AuditRecorder audit;
    private final JsonMapper json;
    private final Clock clock;
    private final String serviceName;
    private final String policyVersion;
    private final Counter rejected;
    private final Counter failures;
    private final Counter duplicates;

    public DomainEventConsumer(String sourceContext, String consumerName, Map<String, List<DomainEventHandler>> handlersByType,
            InboxStore inbox, PlatformTransactionManager jdbcTransactions, TrustedIssuerRegistry tenants,
            AuditRecorder audit, JsonMapper json, Clock clock, MeterRegistry meters, String serviceName,
            String policyVersion) {
        this.sourceContext = sourceContext;
        this.queue = MessagingNames.queue(sourceContext, consumerName);
        this.handlersByType = Map.copyOf(handlersByType);
        this.inbox = inbox;
        this.transaction = new TransactionTemplate(jdbcTransactions);
        this.tenants = tenants;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.serviceName = serviceName;
        this.policyVersion = policyVersion;
        this.rejected = counter(meters, "rollingstone.messaging.consumer.rejected", "Events refused by a check", sourceContext);
        this.failures = counter(meters, "rollingstone.messaging.consumer.failures", "Event handler failures (retried)",
                sourceContext);
        this.duplicates = counter(meters, "rollingstone.messaging.consumer.duplicates", "Redelivered events skipped",
                sourceContext);
    }

    public String queue() {
        return queue;
    }

    @Override
    public void onMessage(Message message) {
        MessageProperties properties = message.getMessageProperties();
        EventEnvelope event;
        TenantKey tenant;
        try {
            event = check(message);
            tenant = TenantKey.of(event.tenant());
        }
        catch (RejectedEvent refusal) {
            refuse(properties, refusal.reason());
            throw refusal;
        }
        List<DomainEventHandler> handlers = handlersByType.get(event.eventType());
        if (handlers == null) {
            return; // not an event this service applies: acknowledge and move on
        }
        try {
            transaction.executeWithoutResult(status -> {
                if (!inbox.recordFirstDelivery(tenant, queue, event.eventId(), event.eventType(), clock.instant())) {
                    duplicates.increment();
                    return;
                }
                for (DomainEventHandler handler : handlers) {
                    handler.handle(tenant, event);
                }
            });
        }
        catch (RuntimeException ex) {
            failures.increment();
            log.warn("Event {} {} from {} failed in a handler and will be redelivered ({})", event.eventType(),
                    event.eventId(), sourceContext, ex.getClass().getSimpleName());
            throw ex;
        }
    }

    private EventEnvelope check(Message message) {
        EventEnvelope event = InboundEnvelopes.verify(message, sourceContext, json);
        if (tenants.all().stream().noneMatch(issuer -> event.tenant().equals(issuer.tenantKey()))) {
            throw new RejectedEvent(Reason.UNKNOWN_TENANT);
        }
        return event;
    }

    /** Audits a refusal (see {@link InboundEnvelopes#refusal}). */
    private void refuse(MessageProperties properties, Reason reason) {
        rejected.increment();
        if (!audit.recordIndependently(InboundEnvelopes.refusal(properties, reason, queue, clock.instant(), serviceName,
                policyVersion))) {
            // The refusal must be recorded: retry the whole message rather than dead-letter it unrecorded.
            throw new IllegalStateException("Audit write failed for a refused event; it will be redelivered");
        }
        log.warn("Refused an event on {} ({}); it goes to the dead-letter queue", queue, reason.code());
    }

    private static Counter counter(MeterRegistry meters, String name, String description, String source) {
        return Counter.builder(name).description(description).tag("source", source).register(meters);
    }
}

package com.rollingstone.messaging.inbox;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.AuditEvent;
import com.rollingstone.audit.AuditEvent.AuditOutcome;
import com.rollingstone.audit.AuditEvent.AuthorizationDecision;
import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.messaging.MessagingNames;
import com.rollingstone.messaging.inbox.RejectedEvent.Reason;
import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.TrustedIssuer;

/**
 * The checks every received event passes before any work, shared by queue consumers and stream readers
 * (FEDRAMP §8 "Messaging"):
 * <ol>
 * <li>it came through the source context's exchange;</li>
 * <li>its AMQP {@code user_id}, which the broker verifies against the authenticated publisher, is the source context's
 * owning service (DEV-08: one publisher per event);</li>
 * <li>the body is a well-formed WMS §17 envelope whose event ID and type match the message properties;</li>
 * <li>the tenant in the envelope, the {@code tenant} header and the routing key agree.</li>
 * </ol>
 * Whether the tenant is registered is the caller's check: the tenant registry itself reads tenants that are not
 * registered yet.
 *
 * <p>Implements: WMS §17 "Event envelope"; FEDRAMP §8 "Messaging", §10; ADR-0005 §3; DEV-08.
 */
public final class InboundEnvelopes {

    private static final Pattern EVENT_ID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern PRINTABLE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private InboundEnvelopes() {
    }

    /** @throws RejectedEvent with the first check that failed */
    public static EventEnvelope verify(Message message, String sourceContext, JsonMapper json) {
        MessageProperties properties = message.getMessageProperties();
        if (!MessagingNames.exchange(sourceContext).equals(properties.getReceivedExchange())) {
            throw new RejectedEvent(Reason.WRONG_EXCHANGE);
        }
        if (!MessagingNames.publisher(sourceContext).equals(properties.getReceivedUserId())) {
            throw new RejectedEvent(Reason.PUBLISHER_MISMATCH);
        }
        EventEnvelope event;
        try {
            event = json.readValue(message.getBody(), EventEnvelope.class);
        }
        catch (RuntimeException malformed) {
            throw new RejectedEvent(Reason.MALFORMED_ENVELOPE);
        }
        if (event.eventId() == null || !EVENT_ID.matcher(event.eventId()).matches() || event.eventType() == null
                || !EventEnvelope.EVENT_TYPE.matcher(event.eventType()).matches() || event.tenant() == null
                || !TrustedIssuer.TENANT_KEY.matcher(event.tenant()).matches()) {
            throw new RejectedEvent(Reason.MALFORMED_ENVELOPE);
        }
        if (!event.eventId().equals(properties.getMessageId()) || !event.eventType().equals(properties.getType())) {
            throw new RejectedEvent(Reason.ENVELOPE_MISMATCH);
        }
        Object header = properties.getHeaders().get("tenant");
        String routingKey = properties.getReceivedRoutingKey();
        if (header == null || !event.tenant().equals(header.toString())
                || !MessagingNames.routingKey(event.tenant(), event.eventType()).equals(routingKey)) {
            throw new RejectedEvent(Reason.TENANT_MISMATCH);
        }
        return event;
    }

    /**
     * The audit event for a refusal. Nothing in the message is trusted, so it has no tenant (FEDRAMP §8); short, plain
     * values the message claimed are recorded in the reason for investigation.
     *
     * @param source where the event was read, e.g. the queue or stream name
     */
    public static AuditEvent refusal(MessageProperties properties, Reason reason, String source, Instant now,
            String serviceName, String policyVersion) {
        String claimedTenant = printable(properties.getHeaders().get("tenant"));
        String eventId = printable(properties.getMessageId());
        return new AuditEvent(UUID.randomUUID(), now, null, null, printable(properties.getReceivedUserId()),
                ActorType.SERVICE, null, serviceName, AuditEvent.AUTHORIZATION, "event.consume",
                "event:" + source + "/" + Objects.requireNonNullElse(eventId, "-"), AuthorizationDecision.DENY,
                policyVersion, AuditOutcome.DENIED, null, null, null, null, null, null,
                reason.code() + (claimedTenant == null ? "" : "; claimed tenant " + claimedTenant));
    }

    /** Untrusted values reach the audit record only when they are short, plain names. */
    static String printable(Object value) {
        return value != null && PRINTABLE_NAME.matcher(value.toString()).matches() ? value.toString() : null;
    }
}

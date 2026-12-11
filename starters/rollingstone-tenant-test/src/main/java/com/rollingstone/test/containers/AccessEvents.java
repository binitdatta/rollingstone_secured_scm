package com.rollingstone.test.containers;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;

import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes {@code UserScopeChanged} and {@code UserDisabled} on {@code rollingstone.access.events}, as the
 * least-privilege {@code rollingstone-access-service} broker user, exactly as rollingstone-access-service does: full
 * state, aggregate {@code User} keyed by the user's subject (WMS §17 revision R6; ADR-0006 §3). For tests of services
 * that keep a scope projection.
 *
 * <p>Implements: ADR-0006 §3; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3, §6 AC6.
 */
public final class AccessEvents {

    public static final String EXCHANGE = "rollingstone.access.events";
    public static final String PUBLISHER = "rollingstone-access-service";

    /** One scope grant; {@code facility} is a warehouse ID or {@code ALL}, zone and owner are optional. */
    public record Grant(String facility, String zone, String owner) {

        public static Grant facility(String facility) {
            return new Grant(facility, null, null);
        }
    }

    private static final JsonMapper JSON = new JsonMapper();
    private static final AtomicLong VERSION = new AtomicLong(System.currentTimeMillis());

    private AccessEvents() {
    }

    /** {@code UserScopeChanged}: the user is active with exactly these grants. */
    public static void scopeChanged(String tenantKey, String subject, Grant... grants) {
        publish("UserScopeChanged", tenantKey, subject, "ACTIVE", List.of(grants), VERSION.incrementAndGet());
    }

    /** {@code UserDisabled}: the user is disabled; their grants are kept in the event, but nothing is allowed. */
    public static void disabled(String tenantKey, String subject, Grant... grants) {
        publish("UserDisabled", tenantKey, subject, "DISABLED", List.of(grants), VERSION.incrementAndGet());
    }

    public static void publish(String eventType, String tenantKey, String subject, String status, List<Grant> grants,
            long aggregateVersion) {
        ConnectionFactory connections = RollingstoneRabbitMq.connectionFactory(PUBLISHER,
                RollingstoneRabbitMq.password("RABBITMQ_ACCESS_PASSWORD"), RollingstoneRabbitMq.BUSINESS_VHOST);
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", subject);
        payload.put("status", status);
        payload.put("scopes", grants.stream().map(grant -> {
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("facility", grant.facility());
            scope.put("zone", grant.zone());
            scope.put("owner", grant.owner());
            return scope;
        }).toList());
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("eventType", eventType);
        envelope.put("schemaVersion", 1);
        envelope.put("tenant", tenantKey);
        envelope.put("facility", null);
        envelope.put("aggregateType", "User");
        envelope.put("aggregateId", subject);
        envelope.put("aggregateVersion", aggregateVersion);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("correlationId", null);
        envelope.put("causationId", null);
        envelope.put("payload", payload);
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
                .messageId(eventId).type(eventType).userId(PUBLISHER).contentType("application/json").deliveryMode(2)
                .headers(Map.of("tenant", tenantKey)).build();
        try (Connection connection = connections.newConnection()) {
            Channel channel = connection.createChannel();
            channel.confirmSelect();
            channel.basicPublish(EXCHANGE, tenantKey + "." + eventType, true, properties,
                    JSON.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8));
            channel.waitForConfirmsOrDie(10_000);
        }
        catch (Exception ex) {
            throw new IllegalStateException("Could not publish " + eventType + " for " + tenantKey, ex);
        }
    }
}

package com.rollingstone.test.containers;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;

import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes tenant events to {@code rollingstone.tenant.events} as {@code rollingstone-tenant-service}, with a verified
 * {@code user_id}, the way the tenant service's relay does. Services under test that read their trusted-issuer
 * allowlist from the tenant stream (Phase 3a §2.2) are given their tenants this way. Versions only increase within a
 * test JVM, so the latest state always wins.
 */
public final class TenantEvents {

    public static final String EXCHANGE = "rollingstone.tenant.events";
    public static final String STREAM = "rollingstone.tenant.events.stream";
    public static final String PUBLISHER = "rollingstone-tenant-service";

    private static final JsonMapper JSON = new JsonMapper();
    private static final AtomicLong VERSION = new AtomicLong(System.currentTimeMillis());

    private TenantEvents() {
    }

    /** The issuer a tenant registry expects: {@code <keycloakUrl>/realms/rollingstone-<tenant>}. */
    public static String issuer(String keycloakUrl, String tenantKey) {
        return keycloakUrl + "/realms/rollingstone-" + tenantKey;
    }

    public static void activated(String keycloakUrl, String tenantKey) {
        publish("TenantActivated", tenantKey, issuer(keycloakUrl, tenantKey), envelope -> { });
    }

    public static void suspended(String keycloakUrl, String tenantKey) {
        publish("TenantSuspended", tenantKey, issuer(keycloakUrl, tenantKey), envelope -> { });
    }

    /** Publishes as the tenant service; {@code customizer} may change the envelope before it is sent. */
    public static void publish(String eventType, String tenantKey, String issuer, Consumer<Map<String, Object>> customizer) {
        publishAs(RollingstoneRabbitMq.connectionFactory(PUBLISHER, RollingstoneRabbitMq.password("RABBITMQ_TENANT_PASSWORD"),
                RollingstoneRabbitMq.BUSINESS_VHOST), PUBLISHER, eventType, tenantKey, issuer, customizer);
    }

    /** Publishes as any user (e.g. the broker administrator, to prove a forged publisher is refused). */
    public static void publishAs(ConnectionFactory connections, String userId, String eventType, String tenantKey,
            String issuer, Consumer<Map<String, Object>> customizer) {
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantKey", tenantKey);
        payload.put("displayName", "Synthetic " + tenantKey);
        payload.put("status", "TenantActivated".equals(eventType) ? "ACTIVE" : "SUSPENDED");
        payload.put("tier", "STANDARD");
        payload.put("cell", "local-1");
        payload.put("realm", "rollingstone-" + tenantKey);
        payload.put("issuer", issuer);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("eventType", eventType);
        envelope.put("schemaVersion", 1);
        envelope.put("tenant", tenantKey);
        envelope.put("facility", null);
        envelope.put("aggregateType", "Tenant");
        envelope.put("aggregateId", tenantKey);
        envelope.put("aggregateVersion", VERSION.incrementAndGet());
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("correlationId", null);
        envelope.put("causationId", null);
        envelope.put("payload", payload);
        customizer.accept(envelope);
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
                .messageId(eventId).type(eventType).userId(userId).contentType("application/json").deliveryMode(2)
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

package com.rollingstone.audit.relay;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.DisposableBean;

/**
 * Publishes audit events to the {@value #EXCHANGE} exchange in the {@code rollingstone-audit} virtual host: a vhost
 * that carries audit events only, so audit never shares an exchange or queue with business events, and never uses
 * the operational log pipeline (FEDRAMP §10).
 *
 * <p>Delivery is confirmed end to end: messages are persistent and mandatory, and a publish succeeds only when the
 * broker confirms it <em>and</em> did not return it as unroutable. Anything else throws, so the event stays in the
 * audit outbox, the relay retries, and the failure raises the alert (FEDRAMP §10 "An audit failure raises an alert").
 * The routing key is the tenant key, or {@code unauthenticated} for callers that never authenticated.
 *
 * <p>Implements: FEDRAMP §10; ADR-0005; DEV-13; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport"; WMS §17 "Reliability".
 */
public class RabbitAuditEventPublisher implements AuditEventPublisher, DisposableBean {

    public static final String EXCHANGE = "rollingstone.audit";

    private final CachingConnectionFactory connections;
    private final RabbitTemplate template;
    private final String serviceName;
    private final Duration timeout;

    public RabbitAuditEventPublisher(BrokerAddress broker, String serviceName, Duration timeout) {
        this.connections = new CachingConnectionFactory(broker.host(), broker.port());
        connections.setUsername(broker.username());
        connections.setPassword(broker.password());
        connections.setVirtualHost(broker.virtualHost());
        connections.setConnectionTimeout((int) timeout.toMillis());
        connections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connections.setPublisherReturns(true);
        connections.setConnectionNameStrategy(factory -> serviceName + "-audit-relay");
        this.template = new RabbitTemplate(connections);
        template.setMandatory(true);
        this.serviceName = serviceName;
        this.timeout = timeout;
    }

    @Override
    public void publish(String key, String eventId, String payload) throws Exception {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId(eventId);
        properties.setType("AuditEvent");
        properties.setAppId(serviceName);
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setHeader("schema_version", 1);
        properties.setHeader("tenant", key);
        CorrelationData correlation = new CorrelationData(eventId);
        template.send(EXCHANGE, key, new Message(payload.getBytes(StandardCharsets.UTF_8), properties), correlation);
        CorrelationData.Confirm confirm = correlation.getFuture().get(timeout.toMillis() + 1_000, TimeUnit.MILLISECONDS);
        ReturnedMessage returned = correlation.getReturned();
        if (returned != null) {
            throw new IOException("Audit event was returned by the broker as unroutable (" + returned.getReplyText() + ")");
        }
        if (!confirm.ack()) {
            throw new IOException("Audit event was not confirmed by the broker (" + confirm.reason() + ")");
        }
    }

    @Override
    public void destroy() {
        connections.destroy();
    }

    /** Where and as whom to connect. */
    public record BrokerAddress(String host, int port, String username, String password, String virtualHost) {

        @Override
        public String toString() {
            // Never print the password (CLAUDE.md "Never log ... secrets").
            return "BrokerAddress[" + username + "@" + host + ":" + port + "/" + virtualHost + "]";
        }
    }
}

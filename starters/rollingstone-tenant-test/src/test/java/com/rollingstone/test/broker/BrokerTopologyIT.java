package com.rollingstone.test.broker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.DefaultConsumer;

import com.rollingstone.test.containers.RollingstoneRabbitMq;

/**
 * Every service user in {@code infra/rabbitmq/definitions.json.tmpl} gets exactly what ADR-0005 §5 grants, enforced
 * by the broker itself:
 * <ul>
 * <li>it may publish to its own context's exchange (confirmed) and to the audit exchange;</li>
 * <li>it may not publish to another context's exchange, so it cannot impersonate another context (DEV-08);</li>
 * <li>it may not claim another user in the AMQP {@code user_id}, which is what lets consumers trust that property;</li>
 * <li>it may not declare topology, nor read any stream but the tenant stream;</li>
 * <li>it may read the tenant stream, which is how every service builds its trusted-issuer allowlist (§2.2).</li>
 * </ul>
 *
 * <p>Implements: FEDRAMP §8 "Messaging", §12 "Messaging"; CLAUDE.md "Least-privilege service accounts"; ADR-0005 §5;
 * DEV-08, DEV-13; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1, AC11.
 */
class BrokerTopologyIT {

    static List<String> contexts() {
        return List.of("inventory", "tenant", "access", "facility", "masterdata");
    }

    private static String user(String context) {
        return "rollingstone-" + context + "-service";
    }

    private static ConnectionFactory as(String context, String vhost) {
        return RollingstoneRabbitMq.connectionFactory(user(context),
                RollingstoneRabbitMq.password("RABBITMQ_" + context.toUpperCase(Locale.ROOT) + "_PASSWORD"), vhost);
    }

    private static String otherContext(String context) {
        return context.equals("inventory") ? "facility" : "inventory";
    }

    @ParameterizedTest
    @MethodSource("contexts")
    void aServiceMayPublishToItsOwnExchangeAsItself(String context) throws Exception {
        try (Connection connection = as(context, RollingstoneRabbitMq.BUSINESS_VHOST).newConnection();
                Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("rollingstone." + context + ".events", "tenant-a.TopologyProbe", true,
                    new AMQP.BasicProperties.Builder().deliveryMode(2).userId(user(context)).build(), body());
            assertThat(channel.waitForConfirms(10_000)).isTrue();
        }
    }

    @ParameterizedTest
    @MethodSource("contexts")
    void aServiceMayPublishAuditEvents(String context) throws Exception {
        try (Connection connection = as(context, RollingstoneRabbitMq.AUDIT_VHOST).newConnection();
                Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("rollingstone.audit", "tenant-a", true,
                    new AMQP.BasicProperties.Builder().deliveryMode(2).build(), body());
            assertThat(channel.waitForConfirms(10_000)).isTrue();
        }
    }

    @ParameterizedTest
    @MethodSource("contexts")
    void aServiceCannotPublishAnotherContextsEvents(String context) {
        assertFails(context, RollingstoneRabbitMq.BUSINESS_VHOST, "ACCESS_REFUSED", channel -> {
            channel.confirmSelect();
            channel.basicPublish("rollingstone." + otherContext(context) + ".events", "tenant-a.Forged", null,
                    body());
            channel.waitForConfirmsOrDie(10_000);
        });
    }

    @ParameterizedTest
    @MethodSource("contexts")
    void aServiceCannotClaimAnotherPublisherInUserId(String context) {
        assertFails(context, RollingstoneRabbitMq.BUSINESS_VHOST, "PRECONDITION_FAILED", channel -> {
            channel.confirmSelect();
            channel.basicPublish("rollingstone." + context + ".events", "tenant-a.Forged", false,
                    new AMQP.BasicProperties.Builder().userId(user(otherContext(context))).build(), body());
            channel.waitForConfirmsOrDie(10_000);
        });
    }

    @ParameterizedTest
    @MethodSource("contexts")
    void aServiceCannotDeclareTopologyOrReadStreams(String context) {
        assertFails(context, RollingstoneRabbitMq.BUSINESS_VHOST, "ACCESS_REFUSED",
                channel -> channel.queueDeclare("rollingstone." + context + ".rogue", true, false, false,
                        Map.of("x-queue-type", "quorum")));
        assertFails(context, RollingstoneRabbitMq.BUSINESS_VHOST, "ACCESS_REFUSED", channel -> {
            channel.basicQos(10);
            channel.basicConsume("rollingstone." + otherContext(context) + ".events.stream", false,
                    Map.of("x-stream-offset", "first"), new DefaultConsumer(channel));
        });
    }

    @ParameterizedTest
    @MethodSource("contexts")
    void everyServiceMayReadTheTenantStream(String context) throws Exception {
        try (Connection connection = as(context, RollingstoneRabbitMq.BUSINESS_VHOST).newConnection()) {
            Channel channel = connection.createChannel();
            assertThat(channel.queueDeclarePassive("rollingstone.tenant.events.stream").getMessageCount()).isNotNegative();
            channel.basicQos(10);
            String tag = channel.basicConsume("rollingstone.tenant.events.stream", false,
                    Map.of("x-stream-offset", "first"), new DefaultConsumer(channel));
            channel.basicCancel(tag);
        }
    }

    interface ChannelAction {
        void run(Channel channel) throws Exception;
    }

    private static void assertFails(String context, String vhost, String code, ChannelAction action) {
        try (Connection connection = as(context, vhost).newConnection()) {
            Channel channel = connection.createChannel();
            assertThatThrownBy(() -> action.run(channel)).satisfies(error -> assertThat(messages(error)).contains(code));
        }
        catch (java.io.IOException | java.util.concurrent.TimeoutException ex) {
            throw new IllegalStateException("Cannot connect as " + user(context), ex);
        }
    }

    private static byte[] body() {
        return "{}".getBytes(StandardCharsets.UTF_8);
    }

    private static String messages(Throwable error) {
        StringBuilder all = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            all.append(current).append(" | ");
        }
        return all.toString();
    }
}

package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.DefaultConsumer;
import com.rabbitmq.client.PossibleAuthenticationFailureException;

import com.rollingstone.test.containers.RollingstoneRabbitMq;

/**
 * The broker enforces least privilege for the inventory service's own user, exactly as
 * {@code infra/rabbitmq/definitions.json.tmpl} declares it: it may publish to its own exchange and nothing else. It
 * cannot declare topology, publish to another exchange, read any queue or stream other than the tenant stream (its
 * trusted-issuer allowlist, Phase 3a §2.2; see BrokerTopologyIT), or touch the audit archive. The
 * broker has no "guest" user. Each refusal comes from RabbitMQ itself (ACCESS_REFUSED, AMQP reply code 403).
 *
 * <p>Implements: FEDRAMP §8 "Messaging" (ACLs), §12 "Messaging" (authenticated clients, topic/queue permissions);
 * CLAUDE.md "Least-privilege service accounts"; ADR-0005; DEV-13.
 */
class BrokerPermissionsIT {

    private static final String USER = "rollingstone-inventory-service";

    private static ConnectionFactory inventory(String vhost) {
        return RollingstoneRabbitMq.connectionFactory(USER, RollingstoneRabbitMq.password("RABBITMQ_INVENTORY_PASSWORD"),
                vhost);
    }

    @Test
    void theServiceMayPublishToItsOwnExchangeAndTheBrokerConfirmsIt() throws Exception {
        try (Connection connection = inventory(RollingstoneRabbitMq.BUSINESS_VHOST).newConnection();
                Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("rollingstone.inventory.events", "tenant-a.PermissionProbe", true,
                    new AMQP.BasicProperties.Builder().deliveryMode(2).build(), "{}".getBytes(StandardCharsets.UTF_8));
            assertThat(channel.waitForConfirms(10_000)).isTrue();
        }
    }

    @Test
    void theServiceCannotPublishToAnyOtherExchange() {
        assertRefused(RollingstoneRabbitMq.BUSINESS_VHOST, channel -> {
            channel.confirmSelect();
            channel.basicPublish("amq.topic", "tenant-a.Anything", null, "{}".getBytes(StandardCharsets.UTF_8));
            channel.waitForConfirmsOrDie(10_000);
        });
    }

    @Test
    void theServiceCannotDeclareQueuesOrExchanges() {
        assertRefused(RollingstoneRabbitMq.BUSINESS_VHOST,
                channel -> channel.queueDeclare("rollingstone.inventory.rogue", true, false, false,
                        Map.of("x-queue-type", "quorum")));
        assertRefused(RollingstoneRabbitMq.BUSINESS_VHOST,
                channel -> channel.exchangeDeclare("rollingstone.inventory.rogue", "topic", true));
    }

    @Test
    void theServiceCannotReadItsOwnEventStream() {
        assertRefused(RollingstoneRabbitMq.BUSINESS_VHOST, channel -> {
            channel.basicQos(10);
            channel.basicConsume("rollingstone.inventory.events.stream", false, Map.of("x-stream-offset", "first"),
                    new DefaultConsumer(channel));
        });
    }

    @Test
    void theServiceCannotReadTheAuditArchive() {
        assertRefused(RollingstoneRabbitMq.AUDIT_VHOST, channel -> channel.basicGet("rollingstone.audit.archive", false));
    }

    @Test
    void thereIsNoGuestUserAndAWrongPasswordIsRefused() {
        assertThatThrownBy(() -> RollingstoneRabbitMq.connectionFactory("guest", "guest",
                RollingstoneRabbitMq.BUSINESS_VHOST).newConnection().close())
                .isInstanceOf(PossibleAuthenticationFailureException.class);
        assertThatThrownBy(() -> RollingstoneRabbitMq.connectionFactory(USER, "not-the-password",
                RollingstoneRabbitMq.BUSINESS_VHOST).newConnection().close())
                .isInstanceOf(PossibleAuthenticationFailureException.class);
    }

    interface ChannelAction {
        void run(Channel channel) throws Exception;
    }

    private static void assertRefused(String vhost, ChannelAction action) {
        try (Connection connection = inventory(vhost).newConnection()) {
            Channel channel = connection.createChannel();
            assertThatThrownBy(() -> action.run(channel))
                    .satisfies(error -> assertThat(messages(error)).contains("ACCESS_REFUSED"));
        }
        catch (java.io.IOException | java.util.concurrent.TimeoutException ex) {
            throw new IllegalStateException("Cannot connect as " + USER, ex);
        }
    }

    private static String messages(Throwable error) {
        StringBuilder all = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            all.append(current).append(" | ");
        }
        return all.toString();
    }
}

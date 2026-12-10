package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.DefaultConsumer;
import com.rabbitmq.client.Envelope;

import tools.jackson.databind.JsonNode;

import com.rollingstone.inventory.events.InventoryOutboxRelay;
import com.rollingstone.test.containers.RollingstoneRabbitMq;

/**
 * AC8: domain events leave through the transactional outbox with the WMS §17 envelope, at least once, confirmed by
 * the broker; an idempotent consumer applies a redelivered event once. The test reads the retained stream
 * {@code rollingstone.inventory.events.stream} from its first offset, the way a consumer rebuilds a projection
 * (WMS §17 "controlled replay"). WMS §17 "Event envelope", "Reliability"; ADR-0005; DEV-13.
 */
class DomainEventsIT extends InventoryITBase {

    @Autowired
    InventoryOutboxRelay relay;

    /** The consumer pattern WMS §17 requires: remember processed event IDs, apply each event once. */
    static final class IdempotentConsumerStub {

        final Set<String> processed = new HashSet<>();
        final Map<String, Long> onHandByBalance = new HashMap<>();

        void accept(JsonNode envelope) {
            if (!processed.add(envelope.get("eventId").asString())) {
                return;
            }
            JsonNode payload = envelope.get("payload");
            onHandByBalance.merge(payload.get("balanceId").asString(), payload.get("quantity").asLong(), Long::sum);
        }
    }

    @Test
    void receiptsAndReservationsArePublishedWithTheFullEnvelope() {
        String balanceId = receive("tenant-a", sku(), 20);
        String reservationId = json(reserve("tenant-a", balanceId, 5, false)).get("id").asString();
        relay.relayOnce();

        StreamMessage allocated = consume(message -> message.body().contains(reservationId), 1).get(0);
        assertThat(allocated.routingKey()).isEqualTo("tenant-a.InventoryAllocated");
        assertThat(allocated.properties().getType()).isEqualTo("InventoryAllocated");
        assertThat(allocated.properties().getDeliveryMode()).isEqualTo(2);
        assertThat(header(allocated, "aggregate_id")).isEqualTo(reservationId);
        JsonNode envelope = JSON.readTree(allocated.body());
        assertThat(allocated.properties().getMessageId()).isEqualTo(envelope.get("eventId").asString());
        assertThat(envelope.get("eventType").asString()).isEqualTo("InventoryAllocated");
        assertThat(envelope.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(envelope.get("tenant").asString()).isEqualTo("tenant-a");
        assertThat(envelope.get("facility").asString()).isEqualTo("WH-1");
        assertThat(envelope.get("aggregateId").asString()).isEqualTo(reservationId);
        for (String field : List.of("eventId", "aggregateVersion", "occurredAt", "correlationId", "causationId")) {
            assertThat(envelope.hasNonNull(field)).as(field).isTrue();
        }
        assertThat(envelope.get("payload").get("reservedQuantity").asLong()).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE aggregate_id IN (?, ?) AND published_at IS NULL",
                balanceId, reservationId)).isZero();
    }

    @Test
    void aRedeliveredEventIsAppliedOnceByAnIdempotentConsumer() {
        String balanceId = receive("tenant-b", sku(), 12);
        relay.relayOnce();
        // Simulate at-least-once redelivery: the relay crashed after sending but before marking the row published.
        jdbc.sql("UPDATE outbox SET published_at = NULL WHERE aggregate_id = ?").param(balanceId).update();
        relay.relayOnce();

        List<StreamMessage> messages = consume(
                message -> balanceId.equals(header(message, "aggregate_id")), 2);
        assertThat(messages).hasSize(2);
        assertThat(messages).allSatisfy(message -> assertThat(message.routingKey()).isEqualTo("tenant-b.InventoryReceived"));
        assertThat(messages.get(0).properties().getMessageId()).isEqualTo(messages.get(1).properties().getMessageId());
        IdempotentConsumerStub consumer = new IdempotentConsumerStub();
        messages.forEach(message -> consumer.accept(JSON.readTree(message.body())));
        assertThat(consumer.processed).hasSize(1);
        assertThat(consumer.onHandByBalance).containsEntry(balanceId, 12L);
    }

    record StreamMessage(String routingKey, AMQP.BasicProperties properties, String body) {
    }

    /** A header as text; other tests also publish to this stream, some without headers. */
    private static String header(StreamMessage message, String name) {
        Map<String, Object> headers = message.properties().getHeaders();
        return headers == null || headers.get(name) == null ? null : headers.get(name).toString();
    }

    /** Reads the stream from its first offset until {@code expected} messages match, or 30 seconds pass. */
    private List<StreamMessage> consume(Predicate<StreamMessage> match, int expected) {
        LinkedBlockingQueue<StreamMessage> received = new LinkedBlockingQueue<>();
        List<StreamMessage> matched = new ArrayList<>();
        try (Connection connection = RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.BUSINESS_VHOST)
                .newConnection(); Channel channel = connection.createChannel()) {
            channel.basicQos(500); // streams require a prefetch limit and manual acknowledgement
            channel.basicConsume("rollingstone.inventory.events.stream", false, Map.of("x-stream-offset", "first"),
                    new DefaultConsumer(channel) {
                        @Override
                        public void handleDelivery(String tag, Envelope envelope, AMQP.BasicProperties properties,
                                byte[] body) throws java.io.IOException {
                            received.add(new StreamMessage(envelope.getRoutingKey(), properties,
                                    new String(body, StandardCharsets.UTF_8)));
                            getChannel().basicAck(envelope.getDeliveryTag(), false);
                        }
                    });
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline && matched.size() < expected) {
                StreamMessage message = received.poll(500, TimeUnit.MILLISECONDS);
                if (message != null && match.test(message)) {
                    matched.add(message);
                }
            }
        }
        catch (Exception ex) {
            throw new IllegalStateException("Cannot read the inventory event stream", ex);
        }
        return matched;
    }
}

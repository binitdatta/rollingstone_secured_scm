package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import tools.jackson.databind.JsonNode;

import com.rollingstone.inventory.events.InventoryOutboxRelay;
import com.rollingstone.test.containers.RollingstoneKafka;

/**
 * AC8: domain events leave through the transactional outbox with the WMS §17 envelope, keyed by aggregate, at least
 * once; an idempotent consumer applies a redelivered event once. WMS §17 "Event envelope", "Reliability"; ADR-0003.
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

        List<ConsumerRecord<String, String>> records = consume(record -> record.value().contains(reservationId), 1);
        ConsumerRecord<String, String> allocated = records.stream().filter(r -> r.value().contains(reservationId))
                .findFirst().orElseThrow();
        assertThat(allocated.key()).isEqualTo(reservationId);
        JsonNode envelope = JSON.readTree(allocated.value());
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

        List<ConsumerRecord<String, String>> records = consume(record -> record.key().equals(balanceId), 2);
        assertThat(records).hasSize(2);
        assertThat(records).allSatisfy(record -> assertThat(record.key()).isEqualTo(balanceId));
        IdempotentConsumerStub consumer = new IdempotentConsumerStub();
        records.forEach(record -> consumer.accept(JSON.readTree(record.value())));
        assertThat(consumer.processed).hasSize(1);
        assertThat(consumer.onHandByBalance).containsEntry(balanceId, 12L);
    }

    private List<ConsumerRecord<String, String>> consume(java.util.function.Predicate<ConsumerRecord<String, String>> match,
            int expected) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, RollingstoneKafka.bootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "inventory-it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> matched = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(InventoryOutboxRelay.TOPIC));
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline && matched.size() < expected) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (match.test(record)) {
                        matched.add(record);
                    }
                }
            }
        }
        return matched;
    }
}

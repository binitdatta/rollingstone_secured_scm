package com.rollingstone.audit.relay;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Publishes audit events to {@code rollingstone.audit.v1} with acks=all and idempotence, using a dedicated producer
 * with String serialization regardless of the service's own Kafka settings. Audit never uses the log pipeline.
 *
 * <p>Implements: FEDRAMP §10; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Transport"; WMS §17 "Reliability".
 */
public class KafkaAuditEventPublisher implements AuditEventPublisher, DisposableBean {

    public static final String TOPIC = "rollingstone.audit.v1";

    private final DefaultKafkaProducerFactory<String, String> producerFactory;
    private final KafkaTemplate<String, String> template;
    private final Duration timeout;

    public KafkaAuditEventPublisher(Map<String, Object> producerProperties, Duration timeout) {
        Map<String, Object> properties = new HashMap<>(producerProperties);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        properties.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        properties.put(ProducerConfig.CLIENT_ID_CONFIG, "rollingstone-audit-relay");
        properties.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, (int) timeout.toMillis());
        properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, (int) timeout.toMillis());
        // delivery.timeout.ms must be at least linger.ms + request.timeout.ms
        properties.put(ProducerConfig.LINGER_MS_CONFIG, 0);
        properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, (int) Math.min(timeout.toMillis() / 2, 30_000));
        this.producerFactory = new DefaultKafkaProducerFactory<>(properties);
        this.template = new KafkaTemplate<>(producerFactory);
        this.timeout = timeout;
    }

    @Override
    public void publish(String key, String eventId, String payload) throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, key, payload);
        record.headers().add("event_id", eventId.getBytes(StandardCharsets.UTF_8));
        record.headers().add("schema_version", "1".getBytes(StandardCharsets.UTF_8));
        template.send(record).get(timeout.toMillis() + 1_000, TimeUnit.MILLISECONDS);
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}

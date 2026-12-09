package com.rollingstone.test.containers;

import org.testcontainers.kafka.KafkaContainer;

/**
 * One Kafka container per test JVM, from the pinned image (WMS §17; docs/plan/PHASE-2-FOUNDATION.md §4.1 "Kafka").
 */
public final class RollingstoneKafka {

    private static KafkaContainer container;

    private RollingstoneKafka() {
    }

    public static synchronized KafkaContainer container() {
        if (container == null) {
            KafkaContainer kafka = new KafkaContainer(PinnedImages.kafka());
            kafka.start();
            container = kafka;
        }
        return container;
    }

    public static String bootstrapServers() {
        return container().getBootstrapServers();
    }
}

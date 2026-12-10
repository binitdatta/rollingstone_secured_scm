package com.rollingstone.messaging.inbox;

import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.context.SmartLifecycle;

/**
 * One listener container per source context, each reading this service's quorum queue
 * {@code rollingstone.<source>.events.<consumer>} with a single consumer per instance. The queue itself, its
 * single-active-consumer flag, delivery limit and dead-letter queue are declared in the broker topology
 * ({@code infra/rabbitmq/definitions.json.tmpl}): services never declare topology (ADR-0005 §5). A missing queue
 * stops the consumer, and is reported by the container, rather than being created on the fly.
 *
 * <p>Implements: WMS §17 "Reliability"; ADR-0005 §3, §5.
 */
public class DomainEventListeners implements SmartLifecycle {

    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();
    private volatile boolean running;

    public DomainEventListeners(ConnectionFactory connections, List<DomainEventConsumer> consumers, int prefetch) {
        for (DomainEventConsumer consumer : consumers) {
            SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connections);
            container.setQueueNames(consumer.queue());
            container.setMessageListener(consumer);
            container.setConcurrentConsumers(1);
            container.setPrefetchCount(prefetch);
            // AUTO: acknowledged after onMessage returns, i.e. after the inbox transaction committed.
            container.setAcknowledgeMode(AcknowledgeMode.AUTO);
            container.setDefaultRequeueRejected(true);
            container.setMissingQueuesFatal(true);
            container.setAutoDeclare(false);
            container.afterPropertiesSet();
            containers.add(container);
        }
    }

    public List<SimpleMessageListenerContainer> containers() {
        return List.copyOf(containers);
    }

    @Override
    public void start() {
        containers.forEach(SimpleMessageListenerContainer::start);
        running = true;
    }

    @Override
    public void stop() {
        containers.forEach(SimpleMessageListenerContainer::stop);
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}

package com.rollingstone.messaging.outbox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.rollingstone.messaging.MessagingNames;
import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * Relays outbox events to the context's {@code rollingstone.<context>.events} exchange, at least once (WMS §17
 * "Reliability"; ADR-0005 §4).
 * <ul>
 * <li>The routing key is {@code <tenant>.<EventType>}, so consumers can bind per tenant or per event type.</li>
 * <li>Events are relayed one tenant at a time, oldest first, and each publish waits for its confirm, so an
 * aggregate's events reach the broker in the order they were written; a consumer queue with a single active consumer
 * keeps that order (WMS §17 "partition ordering by aggregate").</li>
 * <li>A row is marked published only after the broker confirmed the message and did not return it as unroutable.
 * Anything else rolls the batch back: the events stay in the outbox, the next run retries them, the failure counter
 * rises and health turns DOWN.</li>
 * <li>Every message carries the AMQP {@code user_id} of the publishing connection. RabbitMQ refuses a message whose
 * {@code user_id} differs from the authenticated user, so consumers can trust it to name the publisher.</li>
 * </ul>
 * The relay uses its own connection with publisher confirms and returns, independent of the application's
 * {@code spring.rabbitmq.publisher-*} settings.
 *
 * <p>Implements: WMS §17 "Event envelope", "Reliability"; ADR-0005 §4; DEV-02 control 3; DEV-13.
 */
public class OutboxRelay implements SmartLifecycle, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** Snapshot of the relay's state for the health indicator. */
    public record Status(Instant lastSuccess, Instant lastFailure, String lastFailureType, Duration oldestPendingAge,
            long pending) {
    }

    /** Where and as whom to connect. */
    public record BrokerAddress(String host, int port, String username, String password, String virtualHost) {

        @Override
        public String toString() {
            // Never print the password (CLAUDE.md "Never log ... secrets").
            return "BrokerAddress[" + username + "@" + host + ":" + port + "/" + virtualHost + "]";
        }
    }

    private final OutboxStore store;
    private final TransactionTemplate transaction;
    private final CachingConnectionFactory connections;
    private final RabbitTemplate template;
    private final TrustedIssuerRegistry tenants;
    private final Clock clock;
    private final String exchange;
    private final String serviceName;
    private final String brokerUser;
    private final Duration interval;
    private final Duration publishTimeout;
    private final int batchSize;
    private final Counter failures;
    private final AtomicReference<Instant> lastSuccess = new AtomicReference<>();
    private final AtomicReference<Instant> lastFailure = new AtomicReference<>();
    private final AtomicReference<String> lastFailureType = new AtomicReference<>();
    private volatile ScheduledExecutorService scheduler;
    private volatile boolean enabled = true;

    public OutboxRelay(OutboxStore store, PlatformTransactionManager jdbcTransactions, BrokerAddress broker,
            TrustedIssuerRegistry tenants, MeterRegistry meters, Clock clock, String context, String serviceName,
            Duration interval, Duration publishTimeout, int batchSize) {
        this.store = store;
        this.transaction = new TransactionTemplate(jdbcTransactions);
        this.connections = new CachingConnectionFactory(broker.host(), broker.port());
        connections.setUsername(broker.username());
        connections.setPassword(broker.password());
        connections.setVirtualHost(broker.virtualHost());
        connections.setConnectionTimeout((int) publishTimeout.toMillis());
        connections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connections.setPublisherReturns(true);
        connections.setConnectionNameStrategy(factory -> serviceName + "-event-relay");
        this.template = new RabbitTemplate(connections);
        template.setMandatory(true);
        this.tenants = tenants;
        this.clock = clock;
        this.exchange = MessagingNames.exchange(context);
        this.serviceName = serviceName;
        this.brokerUser = broker.username();
        this.interval = interval;
        this.publishTimeout = publishTimeout;
        this.batchSize = batchSize;
        this.failures = Counter.builder("rollingstone.messaging.outbox.relay.failures")
                .description("Domain event relay runs that failed to publish").register(meters);
    }

    public String exchange() {
        return exchange;
    }

    /** Relays every tenant's pending events once. @return the number of events published */
    public int relayOnce() {
        int published = 0;
        try {
            for (TenantPartition partition : partitions()) {
                int count;
                do {
                    count = relayBatch(partition);
                    published += count;
                }
                while (count == batchSize);
            }
            lastSuccess.set(clock.instant());
        }
        catch (RuntimeException ex) {
            failures.increment();
            lastFailure.set(clock.instant());
            // The broker's reason (e.g. ACCESS_REFUSED, connection refused) helps diagnosis and never holds credentials.
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(ex);
            lastFailureType.set(cause.getClass().getSimpleName());
            log.error("Domain event relay failed; events stay in the outbox and will be retried ({}: {})",
                    cause.getClass().getSimpleName(), cause.getMessage());
        }
        return published;
    }

    private int relayBatch(TenantPartition partition) {
        Integer count = transaction.execute(status -> {
            List<OutboxStore.Pending> rows = store.lockPending(partition, batchSize);
            for (OutboxStore.Pending row : rows) {
                publish(partition.tenantIdOrNull(), row);
                store.markPublished(partition, row.id(), clock.instant());
            }
            return rows.size();
        });
        return count == null ? 0 : count;
    }

    private void publish(String tenant, OutboxStore.Pending row) {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId(row.eventId());
        properties.setType(row.eventType());
        properties.setAppId(serviceName);
        properties.setUserId(brokerUser);
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setHeader("tenant", tenant);
        properties.setHeader("aggregate_id", row.aggregateId());
        properties.setHeader("schema_version", 1);
        CorrelationData correlation = new CorrelationData(row.eventId());
        try {
            template.send(exchange, MessagingNames.routingKey(tenant, row.eventType()),
                    new Message(row.envelope().getBytes(StandardCharsets.UTF_8), properties), correlation);
            CorrelationData.Confirm confirm = correlation.getFuture()
                    .get(publishTimeout.toMillis() + 1_000, TimeUnit.MILLISECONDS);
            ReturnedMessage returned = correlation.getReturned();
            if (returned != null) {
                throw new IOException("returned as unroutable: " + returned.getReplyText());
            }
            if (!confirm.ack()) {
                throw new IOException("not confirmed: " + confirm.reason());
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Event publish interrupted", ex);
        }
        catch (Exception ex) {
            throw new IllegalStateException("Event publish failed", ex);
        }
    }

    /**
     * Relays one tenant's pending events now. The scheduled relay covers only tenants on the allowlist; the tenant
     * service uses this to publish {@code TenantActivated}, which is what puts a new tenant on the allowlist.
     *
     * @return the number of events published
     */
    public int relayTenant(TenantKey tenant) {
        TenantPartition partition = TenantPartition.of(tenant);
        int published = 0;
        int count;
        do {
            count = relayBatch(partition);
            published += count;
        }
        while (count == batchSize);
        return published;
    }

    /** Oldest pending event age and total pending, across all tenants. */
    public Status status() {
        Instant oldest = null;
        long pending = 0;
        for (TenantPartition partition : partitions()) {
            Optional<Instant> partitionOldest = store.oldestPending(partition);
            if (partitionOldest.isPresent() && (oldest == null || partitionOldest.get().isBefore(oldest))) {
                oldest = partitionOldest.get();
            }
            pending += store.countPending(partition);
        }
        Duration age = oldest == null ? Duration.ZERO : Duration.between(oldest, clock.instant());
        return new Status(lastSuccess.get(), lastFailure.get(), lastFailureType.get(), age, pending);
    }

    private List<TenantPartition> partitions() {
        List<TenantPartition> partitions = new ArrayList<>();
        for (TrustedIssuer issuer : tenants.all()) {
            partitions.add(TenantPartition.of(TenantKey.of(issuer.tenantKey())));
        }
        return partitions;
    }

    /** Stops scheduled relaying (operations and tests); pending events stay in the outbox. */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public void start() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "rollingstone-event-relay");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            if (enabled) {
                relayOnce();
            }
        }, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
        scheduler = executor;
    }

    @Override
    public void stop() {
        ScheduledExecutorService executor = scheduler;
        if (executor != null) {
            executor.shutdown();
            try {
                executor.awaitTermination(10, TimeUnit.SECONDS);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            scheduler = null;
        }
    }

    @Override
    public boolean isRunning() {
        return scheduler != null;
    }

    @Override
    public void destroy() {
        connections.destroy();
    }
}

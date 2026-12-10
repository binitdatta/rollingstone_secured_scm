package com.rollingstone.inventory.events;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * Relays outbox events to the {@value #EXCHANGE} exchange at least once (WMS §17 "Reliability"; ADR-0005).
 *
 * <ul>
 * <li>The routing key is {@code <tenant>.<EventType>}, so consumers can bind per tenant or per event type.</li>
 * <li>Events are relayed one tenant at a time, oldest first, and each publish waits for its confirm, so an aggregate's
 * events reach the broker in the order they were written; a consumer queue with a single active consumer keeps that
 * order (WMS §17 "partition ordering by aggregate").</li>
 * <li>A row is marked published only after the broker confirmed the message and did not return it as unroutable.
 * Anything else rolls the batch back: the events stay in the outbox and the next run retries them.</li>
 * </ul>
 *
 * <p>Implements: WMS §17 "Event envelope", "Reliability"; ADR-0005; DEV-13; docs/plan/PHASE-2-FOUNDATION.md §5 AC8.
 */
@Component
public class InventoryOutboxRelay {

    public static final String EXCHANGE = "rollingstone.inventory.events";
    private static final Logger log = LoggerFactory.getLogger(InventoryOutboxRelay.class);
    private static final int BATCH = 100;

    private final OutboxStore store;
    private final TransactionTemplate transaction;
    private final RabbitTemplate rabbit;
    private final TrustedIssuerRegistry tenants;
    private final Clock clock;
    private final Counter failures;
    private final boolean enabled;

    public InventoryOutboxRelay(OutboxStore store, javax.sql.DataSource dataSource, RabbitTemplate rabbit,
            TrustedIssuerRegistry tenants, Clock clock, MeterRegistry meters,
            @Value("${rollingstone.inventory.outbox.relay-enabled:true}") boolean enabled) {
        this.store = store;
        // The relay has no tenant context, so it must not open a Hibernate session: plain JDBC transactions.
        PlatformTransactionManager jdbcTransactions = new DataSourceTransactionManager(dataSource);
        this.transaction = new TransactionTemplate(jdbcTransactions);
        this.rabbit = rabbit;
        this.tenants = tenants;
        this.clock = clock;
        this.enabled = enabled;
        this.failures = Counter.builder("rollingstone.inventory.outbox.relay.failures")
                .description("Domain event relay runs that failed to publish").register(meters);
    }

    @Scheduled(fixedDelayString = "${rollingstone.inventory.outbox.relay-interval:PT2S}")
    void scheduled() {
        if (enabled) {
            relayOnce();
        }
    }

    /** @return the number of events published */
    public int relayOnce() {
        int published = 0;
        try {
            for (TenantPartition partition : partitions()) {
                Integer count;
                do {
                    count = transaction.execute(status -> {
                        List<OutboxStore.Pending> rows = store.lockPending(partition, BATCH);
                        for (OutboxStore.Pending row : rows) {
                            publish(partition.tenantIdOrNull(), row);
                            store.markPublished(partition, row.id(), clock.instant());
                        }
                        return rows.size();
                    });
                    published += count == null ? 0 : count;
                }
                while (count != null && count == BATCH);
            }
        }
        catch (RuntimeException ex) {
            failures.increment();
            // The broker's reason (e.g. ACCESS_REFUSED, connection refused) helps diagnosis and never contains credentials.
            Throwable cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(ex);
            log.error("Domain event relay failed; events stay in the outbox and will be retried ({}: {})",
                    cause.getClass().getSimpleName(), cause.getMessage());
        }
        return published;
    }

    private void publish(String tenant, OutboxStore.Pending row) {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId(row.eventId());
        properties.setType(row.eventType());
        properties.setAppId("rollingstone-inventory-service");
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setHeader("tenant", tenant);
        properties.setHeader("aggregate_id", row.aggregateId());
        properties.setHeader("schema_version", 1);
        CorrelationData correlation = new CorrelationData(row.eventId());
        try {
            rabbit.send(EXCHANGE, tenant + "." + row.eventType(),
                    new Message(row.envelope().getBytes(StandardCharsets.UTF_8), properties), correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(10, TimeUnit.SECONDS);
            if (correlation.getReturned() != null) {
                throw new IOException("returned as unroutable: " + correlation.getReturned().getReplyText());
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

    private List<TenantPartition> partitions() {
        List<TenantPartition> partitions = new ArrayList<>();
        for (TrustedIssuer issuer : tenants.all()) {
            partitions.add(TenantPartition.of(TenantKey.of(issuer.tenantKey())));
        }
        return partitions;
    }
}

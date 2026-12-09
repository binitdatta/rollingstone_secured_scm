package com.rollingstone.inventory.events;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * Publishes outbox events to {@value #TOPIC} at least once, keyed by aggregate ID so each aggregate's events stay
 * ordered (WMS §17 "Reliability"). The topic name is provisional until C10 is decided (ADR-0003).
 *
 * <p>Implements: WMS §17 "Reliability"; ADR-0003; docs/plan/PHASE-2-FOUNDATION.md §5 AC8.
 */
@Component
public class InventoryOutboxRelay {

    public static final String TOPIC = "rollingstone.inventory.events.v1";
    private static final Logger log = LoggerFactory.getLogger(InventoryOutboxRelay.class);

    private final OutboxStore store;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, String> kafka;
    private final TrustedIssuerRegistry tenants;
    private final Clock clock;
    private final Counter failures;
    private final boolean enabled;

    public InventoryOutboxRelay(OutboxStore store, javax.sql.DataSource dataSource, KafkaTemplate<String, String> kafka,
            TrustedIssuerRegistry tenants, Clock clock, MeterRegistry meters,
            @Value("${rollingstone.inventory.outbox.relay-enabled:true}") boolean enabled) {
        this.store = store;
        // The relay has no tenant context, so it must not open a Hibernate session: plain JDBC transactions.
        PlatformTransactionManager jdbcTransactions = new DataSourceTransactionManager(dataSource);
        this.transaction = new TransactionTemplate(jdbcTransactions);
        this.kafka = kafka;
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
                        List<OutboxStore.Pending> rows = store.lockPending(partition, 100);
                        for (OutboxStore.Pending row : rows) {
                            try {
                                kafka.send(new ProducerRecord<>(TOPIC, row.aggregateId(), row.envelope()))
                                        .get(10, TimeUnit.SECONDS);
                            }
                            catch (Exception ex) {
                                throw new IllegalStateException("Event publish failed", ex);
                            }
                            store.markPublished(partition, row.id(), clock.instant());
                        }
                        return rows.size();
                    });
                    published += count == null ? 0 : count;
                }
                while (count != null && count == 100);
            }
        }
        catch (RuntimeException ex) {
            failures.increment();
            log.error("Domain event relay failed; events stay in the outbox and will be retried ({})",
                    ex.getClass().getSimpleName());
        }
        return published;
    }

    private List<TenantPartition> partitions() {
        List<TenantPartition> partitions = new ArrayList<>();
        for (TrustedIssuer issuer : tenants.all()) {
            partitions.add(TenantPartition.of(TenantKey.of(issuer.tenantKey())));
        }
        return partitions;
    }
}

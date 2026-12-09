package com.rollingstone.audit.relay;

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
import org.springframework.context.SmartLifecycle;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * Relays pending audit events from the outbox to the audit topic, one tenant partition at a time (every tenant on the
 * allowlist, plus the unauthenticated partition), locking rows with {@code SKIP LOCKED} through {@link AuditOutboxStore} so several replicas can run.
 * A failed publish leaves the rows pending, increments {@code rollingstone_audit_relay_failures_total} and turns
 * health DOWN until a later run succeeds; nothing is dropped.
 *
 * <p>Implements: FEDRAMP §10 "Protection"; DEV-02 control 3; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Never silently dropped".
 */
public class AuditOutboxRelay implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(AuditOutboxRelay.class);

    /** Snapshot of the relay's state for the health indicator. */
    public record Status(Instant lastSuccess, Instant lastFailure, String lastFailureType, Duration oldestPendingAge,
            long pending) {
    }

    private final AuditOutboxStore store;
    private final TransactionTemplate transaction;
    private final AuditEventPublisher publisher;
    private final TrustedIssuerRegistry tenants;
    private final Counter failures;
    private final Clock clock;
    private final Duration interval;
    private final int batchSize;
    private final AtomicReference<Instant> lastSuccess = new AtomicReference<>();
    private final AtomicReference<Instant> lastFailure = new AtomicReference<>();
    private final AtomicReference<String> lastFailureType = new AtomicReference<>();
    private volatile ScheduledExecutorService scheduler;
    private volatile boolean enabled = true;

    public AuditOutboxRelay(AuditOutboxStore store, PlatformTransactionManager transactionManager, AuditEventPublisher publisher,
            TrustedIssuerRegistry tenants, MeterRegistry meters, Clock clock, Duration interval, int batchSize) {
        this.store = store;
        this.transaction = new TransactionTemplate(transactionManager);
        this.publisher = publisher;
        this.tenants = tenants;
        this.clock = clock;
        this.interval = interval;
        this.batchSize = batchSize;
        this.failures = Counter.builder("rollingstone.audit.relay.failures")
                .description("Audit outbox relay runs that failed to publish").register(meters);
    }

    /** Relays every partition once. @return the number of events published */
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
            lastFailureType.set(ex.getClass().getSimpleName());
            log.error("AUDIT RELAY FAILED: events stay in the outbox and will be retried ({})", rootCause(ex));
        }
        return published;
    }

    public int relayBatch(TenantPartition partition) {
        Integer count = transaction.execute(status -> {
            List<AuditOutboxStore.Pending> rows = store.lockPending(partition, batchSize);
            for (AuditOutboxStore.Pending row : rows) {
                try {
                    publisher.publish(partition.tenantIdOrNull() == null ? "unauthenticated" : partition.tenantIdOrNull(),
                            row.eventId(), row.payload());
                }
                catch (Exception ex) {
                    throw new IllegalStateException("Audit publish failed", ex);
                }
                store.markPublished(partition, row.id(), clock.instant());
            }
            return rows.size();
        });
        return count == null ? 0 : count;
    }

    /** Oldest pending event age and total pending, across all partitions. */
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

    List<TenantPartition> partitions() {
        List<TenantPartition> partitions = new ArrayList<>();
        for (TrustedIssuer issuer : tenants.all()) {
            partitions.add(TenantPartition.of(TenantKey.of(issuer.tenantKey())));
        }
        partitions.add(TenantPartition.unauthenticated());
        return partitions;
    }

    /** Stops scheduled relaying (operations and tests); pending events stay in the outbox. */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public void start() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "rollingstone-audit-relay");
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

    private static String rootCause(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }
}

package com.rollingstone.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * Writes audit events. {@link #recordInCurrentTransaction} joins the business transaction, so a failed audit write
 * fails the change. {@link #recordIndependently} is for outcomes with no business transaction (401, 403, failed
 * operations): it uses its own transaction, and if that fails it raises an alert (ERROR log, metric
 * {@code rollingstone_audit_write_failures_total}, health DOWN) rather than dropping the event silently.
 *
 * <p>Implements: FEDRAMP §10 "Protection" (audit failures alert); docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
public class AuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(AuditRecorder.class);

    private final AuditOutboxWriter writer;
    private final TransactionTemplate requiresNew;
    private final TransactionTemplate suspendCaller;
    private final Counter writeFailures;
    private volatile java.time.Instant lastWriteFailure;

    public AuditRecorder(AuditOutboxWriter writer, PlatformTransactionManager transactionManager, MeterRegistry meters) {
        this(writer, transactionManager, null, meters);
    }

    /**
     * @param jdbcTransactions a JDBC transaction manager on the audit DataSource, for the independent write
     * @param callerTransactions the application's primary transaction manager (for example JPA), or null. A caller's
     *        transaction from it is suspended before an independent write: a JPA transaction binds its connection to
     *        the DataSource without marking it as a JDBC transaction, so REQUIRES_NEW on the JDBC manager alone would
     *        reuse that connection, which a failed operation has already marked rollback-only.
     */
    public AuditRecorder(AuditOutboxWriter writer, PlatformTransactionManager jdbcTransactions,
            PlatformTransactionManager callerTransactions, MeterRegistry meters) {
        this.writer = writer;
        this.requiresNew = new TransactionTemplate(jdbcTransactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (callerTransactions != null && callerTransactions != jdbcTransactions) {
            this.suspendCaller = new TransactionTemplate(callerTransactions);
            this.suspendCaller.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        }
        else {
            this.suspendCaller = null;
        }
        this.writeFailures = Counter.builder("rollingstone.audit.write.failures")
                .description("Audit events that could not be written to the outbox").register(meters);
    }

    public void recordInCurrentTransaction(AuditEvent event) {
        writer.write(partitionOf(event), event);
    }

    /** @return true if the event was stored */
    public boolean recordIndependently(AuditEvent event) {
        try {
            if (suspendCaller == null) {
                requiresNew.executeWithoutResult(status -> writer.write(partitionOf(event), event));
            }
            else {
                suspendCaller.executeWithoutResult(suspended ->
                        requiresNew.executeWithoutResult(status -> writer.write(partitionOf(event), event)));
            }
            return true;
        }
        catch (RuntimeException ex) {
            writeFailures.increment();
            lastWriteFailure = java.time.Instant.now();
            log.error("AUDIT WRITE FAILED: event {} type {} action {} outcome {} could not be stored ({})",
                    event.eventId(), event.eventType(), event.action(), event.outcome(), ex.getClass().getSimpleName());
            return false;
        }
    }

    public java.time.Instant lastWriteFailure() {
        return lastWriteFailure;
    }

    static TenantPartition partitionOf(AuditEvent event) {
        return event.tenant() == null ? TenantPartition.unauthenticated() : TenantPartition.of(TenantKey.of(event.tenant()));
    }
}

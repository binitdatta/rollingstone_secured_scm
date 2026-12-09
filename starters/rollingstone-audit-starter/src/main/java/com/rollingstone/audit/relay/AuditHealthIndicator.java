package com.rollingstone.audit.relay;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * DOWN when the most recent relay run failed, when an audit write failed recently, or when the oldest pending audit
 * event is older than the threshold. Alerting is wired to this and to the failure counters.
 *
 * <p>Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Never silently dropped".
 */
public class AuditHealthIndicator extends AbstractHealthIndicator {

    private final AuditOutboxRelay relay;
    private final Supplier<Instant> lastWriteFailure;
    private final Duration maxBacklogAge;
    private final Duration writeFailureWindow;

    public AuditHealthIndicator(AuditOutboxRelay relay, Supplier<Instant> lastWriteFailure, Duration maxBacklogAge,
            Duration writeFailureWindow) {
        super("Audit health check failed");
        this.relay = relay;
        this.lastWriteFailure = lastWriteFailure;
        this.maxBacklogAge = maxBacklogAge;
        this.writeFailureWindow = writeFailureWindow;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        AuditOutboxRelay.Status status = relay.status();
        boolean relayFailing = status.lastFailure() != null
                && (status.lastSuccess() == null || status.lastFailure().isAfter(status.lastSuccess()));
        boolean backlogTooOld = status.oldestPendingAge().compareTo(maxBacklogAge) > 0;
        Instant writeFailure = lastWriteFailure.get();
        boolean recentWriteFailure = writeFailure != null
                && writeFailure.isAfter(Instant.now().minus(writeFailureWindow));
        builder.status(relayFailing || backlogTooOld || recentWriteFailure ? "DOWN" : "UP")
                .withDetail("pending", status.pending())
                .withDetail("oldestPendingSeconds", status.oldestPendingAge().toSeconds())
                .withDetail("relayFailing", relayFailing)
                .withDetail("backlogTooOld", backlogTooOld)
                .withDetail("recentWriteFailure", recentWriteFailure);
    }
}

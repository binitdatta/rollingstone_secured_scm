package com.rollingstone.messaging.outbox;

import java.time.Duration;

import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * DOWN when the most recent relay run failed, or when the oldest pending domain event is older than the threshold.
 *
 * <p>Implements: WMS §17 "Reliability"; ADR-0005 §4.
 */
public class OutboxHealthIndicator extends AbstractHealthIndicator {

    private final OutboxRelay relay;
    private final Duration maxBacklogAge;

    public OutboxHealthIndicator(OutboxRelay relay, Duration maxBacklogAge) {
        super("Domain event relay health check failed");
        this.relay = relay;
        this.maxBacklogAge = maxBacklogAge;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        OutboxRelay.Status status = relay.status();
        boolean relayFailing = status.lastFailure() != null
                && (status.lastSuccess() == null || status.lastFailure().isAfter(status.lastSuccess()));
        boolean backlogTooOld = status.oldestPendingAge().compareTo(maxBacklogAge) > 0;
        builder.status(relayFailing || backlogTooOld ? "DOWN" : "UP")
                .withDetail("pending", status.pending())
                .withDetail("oldestPendingSeconds", status.oldestPendingAge().toSeconds())
                .withDetail("relayFailing", relayFailing)
                .withDetail("backlogTooOld", backlogTooOld);
    }
}

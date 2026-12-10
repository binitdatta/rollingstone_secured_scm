package com.rollingstone.audit;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rollingstone.audit.*} settings.
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
@ConfigurationProperties("rollingstone.audit")
public class AuditProperties {

    /** How often the relay drains the outbox. */
    private Duration relayInterval = Duration.ofSeconds(2);

    /** Rows locked and published per batch and partition. */
    private int relayBatchSize = 100;

    /** How long a publish may wait for broker acknowledgement. */
    private Duration publishTimeout = Duration.ofSeconds(10);

    /** Health is DOWN when the oldest pending event is older than this. */
    private Duration maxBacklogAge = Duration.ofMinutes(2);

    /** Health stays DOWN this long after an audit write failure. */
    private Duration writeFailureWindow = Duration.ofMinutes(5);

    /** Whether this instance runs the relay. */
    private boolean relayEnabled = true;

    /** The broker virtual host that carries audit events only (ADR-0005). */
    private String virtualHost = "rollingstone-audit";

    public Duration getRelayInterval() {
        return relayInterval;
    }

    public void setRelayInterval(Duration relayInterval) {
        this.relayInterval = relayInterval;
    }

    public int getRelayBatchSize() {
        return relayBatchSize;
    }

    public void setRelayBatchSize(int relayBatchSize) {
        this.relayBatchSize = relayBatchSize;
    }

    public Duration getPublishTimeout() {
        return publishTimeout;
    }

    public void setPublishTimeout(Duration publishTimeout) {
        this.publishTimeout = publishTimeout;
    }

    public Duration getMaxBacklogAge() {
        return maxBacklogAge;
    }

    public void setMaxBacklogAge(Duration maxBacklogAge) {
        this.maxBacklogAge = maxBacklogAge;
    }

    public Duration getWriteFailureWindow() {
        return writeFailureWindow;
    }

    public void setWriteFailureWindow(Duration writeFailureWindow) {
        this.writeFailureWindow = writeFailureWindow;
    }

    public boolean isRelayEnabled() {
        return relayEnabled;
    }

    public void setRelayEnabled(boolean relayEnabled) {
        this.relayEnabled = relayEnabled;
    }

    public String getVirtualHost() {
        return virtualHost;
    }

    public void setVirtualHost(String virtualHost) {
        this.virtualHost = virtualHost;
    }
}

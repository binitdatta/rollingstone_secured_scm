package com.rollingstone.messaging;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rollingstone.messaging.*} settings.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1; ADR-0005 §3, §4.
 */
@ConfigurationProperties("rollingstone.messaging")
public class MessagingProperties {

    /**
     * The bounded context this service publishes for, e.g. {@code inventory}: events go to the
     * {@code rollingstone.<context>.events} exchange, which only this service may write to (DEV-08). Unset means the
     * service publishes no domain events.
     */
    private String context;

    private final Outbox outbox = new Outbox();

    private final Consumer consumer = new Consumer();

    private final TenantRegistry tenantRegistry = new TenantRegistry();

    public String getContext() {
        return context;
    }

    public void setContext(String context) {
        this.context = context;
    }

    public Outbox getOutbox() {
        return outbox;
    }

    public Consumer getConsumer() {
        return consumer;
    }

    public TenantRegistry getTenantRegistry() {
        return tenantRegistry;
    }

    /**
     * The trusted-issuer allowlist read from the tenant stream (docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2; DEV-03).
     */
    public static class TenantRegistry {

        /**
         * Whether the allowlist comes from {@code rollingstone.tenant.events.stream} instead of
         * {@code rollingstone.security.trusted-issuers}. Requires {@code rollingstone.security.keycloak-url}.
         */
        private boolean enabled;

        /** How long startup waits for the stream to be read to its end; the service starts DOWN after that. */
        private Duration startupTimeout = Duration.ofSeconds(30);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getStartupTimeout() {
            return startupTimeout;
        }

        public void setStartupTimeout(Duration startupTimeout) {
            this.startupTimeout = startupTimeout;
        }
    }

    /** The outbox relay. */
    public static class Outbox {

        /** Whether this instance runs the relay. */
        private boolean relayEnabled = true;

        /** How often the relay drains the outbox. */
        private Duration relayInterval = Duration.ofSeconds(2);

        /** Rows locked and published per batch and tenant. */
        private int batchSize = 100;

        /** How long a publish may wait for the broker's confirm. */
        private Duration publishTimeout = Duration.ofSeconds(10);

        /** Health is DOWN when the oldest pending event is older than this. */
        private Duration maxBacklogAge = Duration.ofMinutes(5);

        public boolean isRelayEnabled() {
            return relayEnabled;
        }

        public void setRelayEnabled(boolean relayEnabled) {
            this.relayEnabled = relayEnabled;
        }

        public Duration getRelayInterval() {
            return relayInterval;
        }

        public void setRelayInterval(Duration relayInterval) {
            this.relayInterval = relayInterval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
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
    }

    /** The consumers. */
    public static class Consumer {

        /**
         * This service's consumer name: it reads queue {@code rollingstone.<source-context>.events.<name>} for each
         * context it handles events from (ADR-0005 §3). Required as soon as the service has an event handler.
         */
        private String name;

        /** Whether this instance consumes (operations and tests). */
        private boolean enabled = true;

        /** Unacknowledged messages a consumer may hold. */
        private int prefetch = 50;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getPrefetch() {
            return prefetch;
        }

        public void setPrefetch(int prefetch) {
            this.prefetch = prefetch;
        }
    }
}

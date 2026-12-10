package com.rollingstone.audit.fixture;

import com.rollingstone.audit.relay.AuditEventPublisher;

/** Wraps the real RabbitMQ publisher so a test can simulate a broker outage. */
public class SwitchablePublisher implements AuditEventPublisher {

    private final AuditEventPublisher delegate;
    private volatile boolean failing;

    public SwitchablePublisher(AuditEventPublisher delegate) {
        this.delegate = delegate;
    }

    public void setFailing(boolean failing) {
        this.failing = failing;
    }

    @Override
    public void publish(String key, String eventId, String payload) throws Exception {
        if (failing) {
            throw new java.io.IOException("simulated broker outage");
        }
        delegate.publish(key, eventId, payload);
    }
}

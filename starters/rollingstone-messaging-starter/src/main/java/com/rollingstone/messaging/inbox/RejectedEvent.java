package com.rollingstone.messaging.inbox;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;

/**
 * An event that failed a check before any work. It is rejected without requeue, so the broker moves it to the
 * consumer's dead-letter queue (ADR-0005 §3), where it stays for investigation.
 *
 * <p>Implements: FEDRAMP §8 "Messaging" ("validate tenant on consumption"); ADR-0005 §3.
 */
public class RejectedEvent extends AmqpRejectAndDontRequeueException {

    /** Why an event was refused; the code is written to the audit event. */
    public enum Reason {
        WRONG_EXCHANGE("wrong-exchange"),
        PUBLISHER_MISMATCH("publisher-mismatch"),
        MALFORMED_ENVELOPE("malformed-envelope"),
        ENVELOPE_MISMATCH("envelope-mismatch"),
        TENANT_MISMATCH("tenant-mismatch"),
        UNKNOWN_TENANT("unknown-tenant"),
        /** A tenant event naming an issuer other than the tenant's own realm on the configured Keycloak (DEV-03). */
        UNEXPECTED_ISSUER("unexpected-issuer");

        private final String code;

        Reason(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final Reason reason;

    public RejectedEvent(Reason reason) {
        super("Event refused: " + reason.code());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}

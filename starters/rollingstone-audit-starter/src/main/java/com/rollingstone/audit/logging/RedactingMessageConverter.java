package com.rollingstone.audit.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * Logback {@code %redactedMsg}: the formatted message with credentials masked.
 *
 * <p>Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Redaction".
 */
public class RedactingMessageConverter extends MessageConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return Redaction.redact(super.convert(event));
    }
}

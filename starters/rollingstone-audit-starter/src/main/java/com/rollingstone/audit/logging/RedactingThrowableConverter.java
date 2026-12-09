package com.rollingstone.audit.logging;

import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter;
import ch.qos.logback.classic.spi.IThrowableProxy;

/**
 * Logback {@code %redactedEx}: stack traces with credentials in exception messages masked.
 *
 * <p>Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Redaction".
 */
public class RedactingThrowableConverter extends ExtendedThrowableProxyConverter {

    @Override
    protected String throwableProxyToString(IThrowableProxy proxy) {
        return Redaction.redact(super.throwableProxyToString(proxy));
    }
}

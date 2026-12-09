package com.rollingstone.security.web;

import java.util.Optional;
import java.util.regex.Pattern;

import org.slf4j.MDC;

/**
 * Correlation ID conventions shared by logs, audit events and domain events.
 *
 * <p>Implements: FEDRAMP §10 "Event schema" (correlation ID); WMS §17 "Event envelope", §19 "Request controls".
 */
public final class CorrelationId {

    public static final String HEADER = "X-Correlation-ID";
    public static final String MDC_KEY = "correlationId";
    public static final String REQUEST_ATTRIBUTE = CorrelationId.class.getName();
    static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{8,64}");

    private CorrelationId() {
    }

    public static Optional<String> current() {
        return Optional.ofNullable(MDC.get(MDC_KEY));
    }
}

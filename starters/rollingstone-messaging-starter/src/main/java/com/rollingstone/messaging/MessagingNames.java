package com.rollingstone.messaging;

import java.util.regex.Pattern;

/**
 * The ADR-0005 naming rules, in one place.
 *
 * <p>Implements: ADR-0005 §3, §5.
 */
public final class MessagingNames {

    /** Bounded-context and consumer names: lower case, digits and hyphens. */
    public static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,40}");

    private MessagingNames() {
    }

    /** The context's exchange; only its owning service may write to it. */
    public static String exchange(String context) {
        return "rollingstone." + valid(context) + ".events";
    }

    /** A consumer's quorum queue for one source context. */
    public static String queue(String sourceContext, String consumer) {
        return exchange(sourceContext) + "." + valid(consumer);
    }

    /** The broker user of the context's owning service, the only one allowed to publish its events (DEV-08). */
    public static String publisher(String context) {
        return "rollingstone-" + valid(context) + "-service";
    }

    /** The routing key {@code <tenant>.<EventType>}. */
    public static String routingKey(String tenant, String eventType) {
        return tenant + "." + eventType;
    }

    static String valid(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid context or consumer name: " + name);
        }
        return name;
    }
}

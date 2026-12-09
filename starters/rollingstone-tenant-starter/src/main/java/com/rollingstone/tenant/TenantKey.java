package com.rollingstone.tenant;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A validated tenant key, e.g. {@code tenant-a}. The realm is {@code rollingstone-<key>} (DEV-03).
 *
 * <p>Implements: DEV-02, DEV-03; FEDRAMP §8.
 *
 * @param value the key
 */
public record TenantKey(String value) {

    private static final Pattern VALID = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");

    public TenantKey {
        Objects.requireNonNull(value, "value");
        if (!VALID.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid tenant key");
        }
    }

    public static TenantKey of(String value) {
        return new TenantKey(value);
    }

    @Override
    public String toString() {
        return value;
    }
}

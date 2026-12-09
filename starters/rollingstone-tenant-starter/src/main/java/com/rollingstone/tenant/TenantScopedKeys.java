package com.rollingstone.tenant;

import java.util.regex.Pattern;

/**
 * Tenant-prefixed cache keys and object-storage paths, for the downstream scoping of WMS §14 "Isolation". ArchUnit blocks
 * direct use of Spring's cache API outside this package, so raw (unscoped) keys cannot be written.
 *
 * <p>Implements: DEV-02 control 6; WMS §14 "Isolation"; FEDRAMP §8 "Persistence".
 */
public final class TenantScopedKeys {

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private TenantScopedKeys() {
    }

    public static String cacheKey(String... parts) {
        return "t:" + TenantContext.require().value() + ":" + join(":", parts);
    }

    public static String objectPath(String... parts) {
        return "tenants/" + TenantContext.require().value() + "/" + join("/", parts);
    }

    private static String join(String separator, String... parts) {
        if (parts.length == 0) {
            throw new IllegalArgumentException("At least one key segment is required");
        }
        for (String part : parts) {
            if (part == null || !SEGMENT.matcher(part).matches()) {
                throw new IllegalArgumentException("Invalid key segment");
            }
        }
        return String.join(separator, parts);
    }
}

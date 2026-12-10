package com.rollingstone.security.token;

import java.net.URI;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One trusted token issuer: a Keycloak tenant realm {@code rollingstone-<tenant-key>} and its JWKS location, or the
 * tenant-less platform realm {@code rollingstone-platform} (DEV-12 point 2), whose {@link #tenantKey()} is {@code null}.
 *
 * <p>Implements: DEV-03 "multi-issuer validation", "tenant comes only from the validated token"; DEV-12.
 *
 * @param tenantKey the tenant key, the realm being {@code rollingstone-<tenantKey>}; {@code null} for the platform realm
 * @param issuer the exact {@code iss} value tokens carry
 * @param jwksUri where the realm's signing keys are fetched from
 */
public record TrustedIssuer(String tenantKey, String issuer, URI jwksUri) {

    public static final Pattern TENANT_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");
    public static final String REALM_PREFIX = "rollingstone-";
    public static final String PLATFORM_REALM = REALM_PREFIX + "platform";

    /** Keys no tenant may have, because their realm names belong to the platform (WMS §14 "Provisioning"). */
    public static final Set<String> RESERVED_TENANT_KEYS = Set.of("platform");

    public TrustedIssuer {
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(jwksUri, "jwksUri");
        if (tenantKey == null) {
            if (!issuer.endsWith("/realms/" + PLATFORM_REALM)) {
                throw new IllegalArgumentException("Issuer " + issuer + " is not the realm " + PLATFORM_REALM);
            }
        }
        else {
            if (!isValidTenantKey(tenantKey)) {
                throw new IllegalArgumentException("Invalid or reserved tenant key: " + tenantKey);
            }
            String expectedSuffix = "/realms/" + REALM_PREFIX + tenantKey;
            if (!issuer.endsWith(expectedSuffix)) {
                throw new IllegalArgumentException("Issuer " + issuer + " is not the realm " + REALM_PREFIX + tenantKey
                        + " (DEV-03: one realm per tenant, named rollingstone-<tenant-key>)");
            }
        }
    }

    /** A well-formed tenant key that is not reserved for the platform. */
    public static boolean isValidTenantKey(String tenantKey) {
        return tenantKey != null && TENANT_KEY.matcher(tenantKey).matches() && !RESERVED_TENANT_KEYS.contains(tenantKey);
    }

    /** Builds an entry whose JWKS location is Keycloak's standard certs endpoint for the realm. */
    public static TrustedIssuer keycloak(String tenantKey, String issuer) {
        return new TrustedIssuer(tenantKey, issuer, URI.create(issuer + "/protocol/openid-connect/certs"));
    }

    /** The platform realm's issuer (DEV-12 point 2): trusted only by platform endpoints, and its tokens carry no tenant. */
    public static TrustedIssuer platform(String issuer) {
        return keycloak(null, issuer);
    }

    /** {@code <keycloak-url>/realms/rollingstone-<tenantKey>}: the only issuer a tenant may have (DEV-03). */
    public static String tenantIssuer(String keycloakUrl, String tenantKey) {
        return stripTrailingSlash(keycloakUrl) + "/realms/" + REALM_PREFIX + tenantKey;
    }

    public boolean isPlatform() {
        return tenantKey == null;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}

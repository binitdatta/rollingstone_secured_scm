package com.rollingstone.security.token;

import java.net.URI;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One trusted token issuer: a Keycloak tenant realm {@code rollingstone-<tenant-key>} and its JWKS location.
 *
 * <p>Implements: DEV-03 "multi-issuer validation", "tenant comes only from the validated token".
 *
 * @param tenantKey the tenant key; the realm name is {@code rollingstone-<tenantKey>}
 * @param issuer the exact {@code iss} value tokens carry
 * @param jwksUri where the realm's signing keys are fetched from
 */
public record TrustedIssuer(String tenantKey, String issuer, URI jwksUri) {

    public static final Pattern TENANT_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");
    public static final String REALM_PREFIX = "rollingstone-";

    public TrustedIssuer {
        Objects.requireNonNull(tenantKey, "tenantKey");
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(jwksUri, "jwksUri");
        if (!TENANT_KEY.matcher(tenantKey).matches()) {
            throw new IllegalArgumentException("Invalid tenant key: " + tenantKey);
        }
        String expectedSuffix = "/realms/" + REALM_PREFIX + tenantKey;
        if (!issuer.endsWith(expectedSuffix)) {
            throw new IllegalArgumentException("Issuer " + issuer + " is not the realm " + REALM_PREFIX + tenantKey
                    + " (DEV-03: one realm per tenant, named rollingstone-<tenant-key>)");
        }
    }

    /** Builds an entry whose JWKS location is Keycloak's standard certs endpoint for the realm. */
    public static TrustedIssuer keycloak(String tenantKey, String issuer) {
        return new TrustedIssuer(tenantKey, issuer, URI.create(issuer + "/protocol/openid-connect/certs"));
    }
}

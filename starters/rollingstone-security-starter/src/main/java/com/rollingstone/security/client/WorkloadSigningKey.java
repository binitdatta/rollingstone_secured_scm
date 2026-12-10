package com.rollingstone.security.client;

import java.util.Map;
import java.util.Objects;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

/**
 * The service's one workload key pair (DEV-12: one key pair per service, published by JWKS URL). The private half signs
 * {@code private_key_jwt} client assertions in every realm; only the public half ever leaves the process, through
 * {@link WorkloadJwksEndpoint}.
 *
 * <p>Implements: DEV-04, DEV-12; FEDRAMP §7, §9; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 (D7).
 */
public record WorkloadSigningKey(RSAKey key) {

    public WorkloadSigningKey {
        Objects.requireNonNull(key, "key");
        if (!key.isPrivate()) {
            throw new IllegalArgumentException("A workload signing key needs its private half");
        }
        if (key.getKeyID() == null || key.getKeyID().isBlank()) {
            throw new IllegalArgumentException("A workload signing key needs a key ID");
        }
    }

    public String keyId() {
        return key.getKeyID();
    }

    /** The public JWK set Keycloak fetches from the client's {@code jwks.url}: no private parameters. */
    public Map<String, Object> publicJwkSet() {
        return new JWKSet(key.toPublicJWK()).toJSONObject(true);
    }
}

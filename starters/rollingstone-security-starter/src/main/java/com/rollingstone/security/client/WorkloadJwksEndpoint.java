package com.rollingstone.security.client;

import java.util.Map;

import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;

/**
 * {@code GET /actuator/jwks} on the private management port: the public key set of this service's workload key. Every
 * {@code rollingstone-<service>-client} (tenant realms) and the provisioner client (master realm) reference it as their
 * {@code jwks.url}, so a new tenant realm needs no key material and a key rotation changes no realm (DEV-12).
 *
 * <p>The management port is reachable only inside the boundary (FEDRAMP §5 "Web/API hardening"). The set holds public
 * keys only; it is readable without a token, like any JWKS document, because Keycloak fetches it unauthenticated.
 *
 * <p>Implements: DEV-04, DEV-12; FEDRAMP §4 "OAuth2"; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 (D7).
 */
@WebEndpoint(id = WorkloadJwksEndpoint.ID)
public class WorkloadJwksEndpoint {

    public static final String ID = "jwks";

    private final WorkloadSigningKey signingKey;

    public WorkloadJwksEndpoint(WorkloadSigningKey signingKey) {
        this.signingKey = signingKey;
    }

    @ReadOperation(produces = { "application/jwk-set+json", "application/json" })
    public Map<String, Object> keys() {
        return signingKey.publicJwkSet();
    }
}

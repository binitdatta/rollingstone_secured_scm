package com.rollingstone.security.token;

import java.util.Collection;
import java.util.Optional;

/**
 * The allowlist of trusted issuers. Tokens from any other issuer are rejected before discovery or a JWKS fetch.
 * In Phase 2 it is filled from configuration; from Phase 3, {@code rollingstone-tenant-service} fills it.
 *
 * <p>Implements: DEV-03; FEDRAMP §5 "Token validation"; docs/plan/PHASE-2-FOUNDATION.md §2.1.
 */
public interface TrustedIssuerRegistry {

    Optional<TrustedIssuer> findByIssuer(String issuer);

    Collection<TrustedIssuer> all();
}

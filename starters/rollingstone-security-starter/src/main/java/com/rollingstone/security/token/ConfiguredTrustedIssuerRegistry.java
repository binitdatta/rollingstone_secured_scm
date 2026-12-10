package com.rollingstone.security.token;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link TrustedIssuerRegistry} built from {@code rollingstone.security.trusted-issuers}.
 *
 * <p>Implements: DEV-03; docs/plan/PHASE-2-FOUNDATION.md §2.1 ("In Phase 2 the registry is filled from per-environment
 * configuration").
 */
public final class ConfiguredTrustedIssuerRegistry implements TrustedIssuerRegistry {

    private final Map<String, TrustedIssuer> byIssuer;

    public ConfiguredTrustedIssuerRegistry(List<TrustedIssuer> issuers) {
        Map<String, TrustedIssuer> map = new LinkedHashMap<>();
        Map<String, String> tenants = new LinkedHashMap<>();
        for (TrustedIssuer issuer : issuers) {
            if (issuer.isPlatform()) {
                throw new IllegalArgumentException("The platform issuer is never a tenant issuer (DEV-12 point 2); "
                        + "configure it as rollingstone.security.platform-issuer-uri");
            }
            if (map.putIfAbsent(issuer.issuer(), issuer) != null) {
                throw new IllegalArgumentException("Duplicate trusted issuer " + issuer.issuer());
            }
            String previous = tenants.putIfAbsent(issuer.tenantKey(), issuer.issuer());
            if (previous != null) {
                throw new IllegalArgumentException("Tenant " + issuer.tenantKey() + " has two issuers");
            }
        }
        this.byIssuer = Map.copyOf(map);
    }

    @Override
    public Optional<TrustedIssuer> findByIssuer(String issuer) {
        return issuer == null ? Optional.empty() : Optional.ofNullable(byIssuer.get(issuer));
    }

    @Override
    public Collection<TrustedIssuer> all() {
        return byIssuer.values();
    }
}

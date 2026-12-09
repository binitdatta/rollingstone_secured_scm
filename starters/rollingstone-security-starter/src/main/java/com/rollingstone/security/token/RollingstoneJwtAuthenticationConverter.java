package com.rollingstone.security.token;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Converts a validated JWT into a {@link RollingstoneAuthenticationToken}: realm roles become {@code ROLE_*} and scopes
 * become {@code SCOPE_*}. The tenant is the trusted issuer's tenant key (already checked against the claim).
 *
 * <p>Implements: DEV-03; FEDRAMP §5 "Authorization"; docs/plan/PHASE-2-FOUNDATION.md §2.1.
 */
public final class RollingstoneJwtAuthenticationConverter implements Converter<Jwt, RollingstoneAuthenticationToken> {

    private final TrustedIssuer issuer;

    public RollingstoneJwtAuthenticationConverter(TrustedIssuer issuer) {
        this.issuer = issuer;
    }

    @Override
    public RollingstoneAuthenticationToken convert(Jwt jwt) {
        Set<String> roles = realmRoles(jwt);
        Set<String> scopes = scopes(jwt);
        List<GrantedAuthority> authorities = new ArrayList<>();
        roles.forEach(role -> authorities.add(new SimpleGrantedAuthority("ROLE_" + role)));
        scopes.forEach(scope -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope)));
        String thumbprint = confirmationThumbprint(jwt);
        RollingstonePrincipal principal = new RollingstonePrincipal(
                jwt.getSubject(),
                issuer.tenantKey(),
                jwt.getClaimAsString(RollingstoneClaims.AUTHORIZED_PARTY),
                ActorType.fromClaim(jwt.getClaim(RollingstoneClaims.ACTOR_TYPE)).orElseThrow(),
                roles,
                scopes,
                authMethod(jwt, thumbprint),
                thumbprint);
        return new RollingstoneAuthenticationToken(jwt, principal, authorities);
    }

    static String confirmationThumbprint(Jwt jwt) {
        Object cnf = jwt.getClaim(RollingstoneClaims.CONFIRMATION);
        if (cnf instanceof Map<?, ?> map && map.get(RollingstoneClaims.JWK_THUMBPRINT) instanceof String jkt) {
            return jkt;
        }
        return null;
    }

    private static String authMethod(Jwt jwt, String thumbprint) {
        String presentation = thumbprint != null ? "jwt-dpop" : "jwt-bearer";
        List<String> amr = jwt.getClaimAsStringList(RollingstoneClaims.AUTH_METHOD_REFERENCES);
        return amr == null || amr.isEmpty() ? presentation : presentation + ";amr=" + String.join(",", amr);
    }

    private static Set<String> realmRoles(Jwt jwt) {
        Object realmAccess = jwt.getClaim(RollingstoneClaims.REALM_ACCESS);
        Set<String> roles = new LinkedHashSet<>();
        if (realmAccess instanceof Map<?, ?> map && map.get(RollingstoneClaims.ROLES) instanceof Collection<?> values) {
            values.forEach(value -> roles.add(String.valueOf(value)));
        }
        return roles;
    }

    private static Set<String> scopes(Jwt jwt) {
        String scope = jwt.getClaimAsString(RollingstoneClaims.SCOPE);
        Set<String> scopes = new LinkedHashSet<>();
        if (scope != null) {
            for (String value : scope.trim().split("\\s+")) {
                if (!value.isEmpty()) {
                    scopes.add(value);
                }
            }
        }
        return scopes;
    }
}

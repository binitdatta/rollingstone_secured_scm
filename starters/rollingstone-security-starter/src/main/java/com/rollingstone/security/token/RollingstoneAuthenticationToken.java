package com.rollingstone.security.token;

import java.io.Serial;
import java.util.Collection;
import java.util.Map;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;

/**
 * Authentication for a validated Rollingstone access token. Its principal is a {@link RollingstonePrincipal}.
 * It extends {@link AbstractOAuth2TokenAuthenticationToken} so Spring Security's DPoP provider can verify the
 * {@code cnf} binding (DEV-05).
 *
 * <p>Implements: DEV-03, DEV-05; FEDRAMP §5.
 */
public class RollingstoneAuthenticationToken extends AbstractOAuth2TokenAuthenticationToken<Jwt> {

    @Serial
    private static final long serialVersionUID = 1L;

    private final RollingstonePrincipal rollingstonePrincipal;

    public RollingstoneAuthenticationToken(Jwt jwt, RollingstonePrincipal principal,
            Collection<? extends GrantedAuthority> authorities) {
        super(jwt, principal, jwt, authorities);
        this.rollingstonePrincipal = principal;
        setAuthenticated(true);
    }

    public RollingstonePrincipal rollingstonePrincipal() {
        return rollingstonePrincipal;
    }

    @Override
    public Map<String, Object> getTokenAttributes() {
        return getToken().getClaims();
    }

    @Override
    public String getName() {
        return rollingstonePrincipal.subject();
    }
}

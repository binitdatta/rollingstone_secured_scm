package com.rollingstone.security.token;

import java.text.ParseException;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.nimbusds.jwt.JWT;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.PlainJWT;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Multi-issuer resolution for tenant realms (DEV-03).
 *
 * <ol>
 *   <li>The issuer is read from the <em>unverified</em> token only to choose a decoder.</li>
 *   <li>Platform endpoints (DEV-12 point 2) accept only the platform issuer; every other endpoint accepts only issuers
 *       on the {@link TrustedIssuerRegistry} allowlist, which never holds the platform issuer. Any other issuer is
 *       rejected immediately: no discovery and no JWKS request is ever sent to it.</li>
 *   <li>For a trusted issuer, a cached per-issuer decoder verifies signature (RS256/PS256), expiry, issuer, audience,
 *       tenant claim, actor type and token type.</li>
 *   <li>Sender constraint (DEV-05): a token bound to a DPoP key ({@code cnf.jkt}) is accepted only with the
 *       {@code DPoP} scheme, where Spring Security verifies the proof and the binding. When DPoP is required for this
 *       service, bearer tokens are rejected.</li>
 * </ol>
 *
 * <p>Implements: DEV-03, DEV-05, DEV-12; FEDRAMP §5 "Token validation"; docs/plan/PHASE-2-FOUNDATION.md §2.1.
 */
public final class RollingstoneAuthenticationManagerResolver implements AuthenticationManagerResolver<HttpServletRequest> {

    private static final String DPOP_SCHEME = "dpop ";

    private final TrustedIssuerRegistry registry;
    private final Function<TrustedIssuer, JwtDecoder> decoderFactory;
    private final boolean requireDpop;
    private final Optional<TrustedIssuer> platformIssuer;
    private final RequestMatcher platformRequests;
    private final Map<String, AuthenticationManager> managers = new ConcurrentHashMap<>();

    public RollingstoneAuthenticationManagerResolver(TrustedIssuerRegistry registry,
            Function<TrustedIssuer, JwtDecoder> decoderFactory, boolean requireDpop) {
        this(registry, decoderFactory, requireDpop, Optional.empty(), request -> false);
    }

    /**
     * @param platformIssuer the platform realm's issuer, if this service has platform endpoints
     * @param platformRequests the platform endpoints: they accept the platform issuer and nothing else
     */
    public RollingstoneAuthenticationManagerResolver(TrustedIssuerRegistry registry,
            Function<TrustedIssuer, JwtDecoder> decoderFactory, boolean requireDpop,
            Optional<TrustedIssuer> platformIssuer, RequestMatcher platformRequests) {
        platformIssuer.ifPresent(issuer -> {
            if (!issuer.isPlatform()) {
                throw new IllegalArgumentException("Not the platform realm: " + issuer.issuer());
            }
        });
        this.registry = registry;
        this.decoderFactory = decoderFactory;
        this.requireDpop = requireDpop;
        this.platformIssuer = platformIssuer;
        this.platformRequests = platformRequests;
    }

    @Override
    public AuthenticationManager resolve(HttpServletRequest request) {
        return authentication -> authenticate(request, authentication);
    }

    private Authentication authenticate(HttpServletRequest request, Authentication authentication) {
        if (!(authentication instanceof BearerTokenAuthenticationToken bearer)) {
            throw new InvalidBearerTokenException("Unsupported authentication request");
        }
        String issuer = unverifiedIssuer(bearer.getToken());
        TrustedIssuer trusted = (platformRequests.matches(request)
                ? platformIssuer.filter(platform -> platform.issuer().equals(issuer))
                : registry.findByIssuer(issuer).filter(tenant -> !tenant.isPlatform()))
                .orElseThrow(() -> new InvalidBearerTokenException("The token issuer is not trusted"));
        AuthenticationManager manager = managers.computeIfAbsent(trusted.issuer(), key -> createManager(trusted));
        Authentication result = manager.authenticate(bearer);
        if (!(result instanceof RollingstoneAuthenticationToken token)) {
            throw new InvalidBearerTokenException("Unexpected authentication result");
        }
        enforceSenderConstraint(request, token);
        return token;
    }

    private AuthenticationManager createManager(TrustedIssuer issuer) {
        JwtAuthenticationProvider provider = new JwtAuthenticationProvider(decoderFactory.apply(issuer));
        provider.setJwtAuthenticationConverter(new RollingstoneJwtAuthenticationConverter(issuer));
        return new ProviderManager(provider);
    }

    private void enforceSenderConstraint(HttpServletRequest request, RollingstoneAuthenticationToken token) {
        boolean dpopScheme = usesDpopScheme(request);
        boolean bound = token.rollingstonePrincipal().deviceKeyThumbprint() != null;
        if (bound && !dpopScheme) {
            throw new InvalidBearerTokenException("A sender-constrained token must be presented with a DPoP proof");
        }
        if (requireDpop && !dpopScheme) {
            throw new InvalidBearerTokenException("This service requires DPoP-bound access tokens");
        }
        if (dpopScheme && !bound) {
            throw new InvalidBearerTokenException("The DPoP scheme requires a sender-constrained token");
        }
    }

    public static boolean usesDpopScheme(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        return authorization != null && authorization.toLowerCase(Locale.ROOT).startsWith(DPOP_SCHEME);
    }

    static String unverifiedIssuer(String token) {
        try {
            JWT jwt = JWTParser.parse(token);
            if (jwt instanceof PlainJWT) {
                throw new InvalidBearerTokenException("Unsigned tokens are not accepted");
            }
            String issuer = jwt.getJWTClaimsSet().getIssuer();
            if (issuer == null) {
                throw new InvalidBearerTokenException("The token has no issuer");
            }
            return issuer;
        }
        catch (ParseException ex) {
            throw new InvalidBearerTokenException("The token is malformed");
        }
    }
}

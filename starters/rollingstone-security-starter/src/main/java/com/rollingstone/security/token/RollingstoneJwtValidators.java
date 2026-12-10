package com.rollingstone.security.token;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

/**
 * The validators every Rollingstone access token must pass, per trusted issuer: issuer, expiry/not-before with a small
 * skew, audience, tenant claim equal to the realm's tenant key (absent for the platform realm), a known actor type, and an
 * access-token type.
 *
 * <p>Implements: DEV-03, DEV-12; FEDRAMP §5 "Token validation"; docs/plan/PHASE-2-FOUNDATION.md §2.1 "Per-issuer decoders".
 */
public final class RollingstoneJwtValidators {

    /** Keycloak marks access tokens {@code Bearer}, or {@code DPoP} when sender-constrained. ID and refresh tokens differ. */
    static final Set<String> ACCESS_TOKEN_TYPES = Set.of("Bearer", "DPoP");

    private RollingstoneJwtValidators() {
    }

    public static OAuth2TokenValidator<Jwt> forIssuer(TrustedIssuer issuer, String audience, Duration clockSkew) {
        return new DelegatingOAuth2TokenValidator<>(List.of(
                new JwtTimestampValidator(clockSkew),
                new JwtIssuerValidator(issuer.issuer()),
                requireExpiry(),
                audience(audience),
                issuer.isPlatform() ? noTenant() : tenant(issuer.tenantKey()),
                actorType(),
                accessTokenType()));
    }

    static OAuth2TokenValidator<Jwt> requireExpiry() {
        return jwt -> jwt.getExpiresAt() != null ? OAuth2TokenValidatorResult.success()
                : failure("The token has no expiry");
    }

    static OAuth2TokenValidator<Jwt> audience(String audience) {
        return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(audience)
                ? OAuth2TokenValidatorResult.success()
                : failure("The token is not intended for this service");
    }

    static OAuth2TokenValidator<Jwt> tenant(String tenantKey) {
        return jwt -> tenantKey.equals(jwt.getClaimAsString(RollingstoneClaims.TENANT))
                ? OAuth2TokenValidatorResult.success()
                : failure("The tenant claim does not match the issuer realm");
    }

    /** Platform tokens are tenant-less (DEV-12 point 2): a token that names a tenant is not a platform token. */
    static OAuth2TokenValidator<Jwt> noTenant() {
        return jwt -> !jwt.hasClaim(RollingstoneClaims.TENANT)
                ? OAuth2TokenValidatorResult.success()
                : failure("A platform token must not carry a tenant");
    }

    static OAuth2TokenValidator<Jwt> actorType() {
        return jwt -> ActorType.fromClaim(jwt.getClaim(RollingstoneClaims.ACTOR_TYPE)).isPresent()
                ? OAuth2TokenValidatorResult.success()
                : failure("The token has no valid actor type");
    }

    static OAuth2TokenValidator<Jwt> accessTokenType() {
        return jwt -> ACCESS_TOKEN_TYPES.contains(jwt.getClaimAsString(RollingstoneClaims.TOKEN_TYPE))
                ? OAuth2TokenValidatorResult.success()
                : failure("The token is not an access token");
    }

    private static OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, description, null));
    }
}

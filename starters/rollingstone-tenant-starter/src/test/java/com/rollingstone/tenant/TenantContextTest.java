package com.rollingstone.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.RollingstonePrincipal;

/** DEV-02, DEV-03, FEDRAMP §8: tenant comes only from the validated token, and everything fails closed without one. */
class TenantContextTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    static void authenticateAs(String tenant) {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "RS256").subject("user-1").claim("tenant", tenant).build();
        RollingstonePrincipal principal = new RollingstonePrincipal("user-1", tenant, "rollingstone-web", ActorType.HUMAN,
                Set.of(), Set.of(), "jwt-bearer", null);
        SecurityContextHolder.getContext().setAuthentication(new RollingstoneAuthenticationToken(jwt, principal, List.of()));
    }

    @Test
    void tenantComesFromTheValidatedToken() {
        authenticateAs("tenant-a");
        assertThat(TenantContext.require()).isEqualTo(TenantKey.of("tenant-a"));
        assertThat(RollingstoneTenantIdentifierResolver.strict().resolveCurrentTenantIdentifier()).isEqualTo("tenant-a");
    }

    @Test
    void noTenantFailsClosedWith403() {
        assertThat(TenantContext.current()).isEmpty();
        assertThatThrownBy(TenantContext::require).isInstanceOf(MissingTenantContextException.class)
                .satisfies(ex -> assertThat(((MissingTenantContextException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> RollingstoneTenantIdentifierResolver.strict().resolveCurrentTenantIdentifier())
                .isInstanceOf(MissingTenantContextException.class);
    }

    @Test
    void otherAuthenticationTypesNeverProvideATenant() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("tenant-a", "x", "ROLE_x"));
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    void beforeStartupOnlyASentinelThatMatchesNoTenantIsUsed() {
        RollingstoneTenantIdentifierResolver resolver = new RollingstoneTenantIdentifierResolver();
        String sentinel = resolver.resolveCurrentTenantIdentifier();
        assertThatThrownBy(() -> TenantKey.of(sentinel)).isInstanceOf(IllegalArgumentException.class);
        resolver.onApplicationEvent(null);
        assertThatThrownBy(resolver::resolveCurrentTenantIdentifier).isInstanceOf(MissingTenantContextException.class);
    }

    @Test
    void hibernateHasNoRootTenant() {
        assertThat(RollingstoneTenantIdentifierResolver.strict().isRoot("tenant-a")).isFalse();
        assertThat(RollingstoneTenantIdentifierResolver.strict().isRoot("root")).isFalse();
    }

    @Test
    void guardReportsCrossTenantValuesAsNotFound() {
        authenticateAs("tenant-b");
        TenantGuard guard = new TenantGuard();
        TenantOwned other = () -> "tenant-a";
        TenantOwned mine = () -> "tenant-b";
        assertThat(guard.owns(mine)).isTrue();
        assertThat(guard.owns(Optional.empty())).isTrue();
        assertThatThrownBy(() -> guard.owns(other)).isInstanceOf(TenantResourceNotFoundException.class)
                .satisfies(ex -> assertThat(((TenantResourceNotFoundException) ex).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> guard.owns(List.of(mine, other))).isInstanceOf(TenantResourceNotFoundException.class);
    }

    @Test
    void keysAndPathsAreTenantPrefixed() {
        authenticateAs("tenant-a");
        assertThat(TenantScopedKeys.cacheKey("availability", "sku-1")).isEqualTo("t:tenant-a:availability:sku-1");
        assertThat(TenantScopedKeys.objectPath("labels", "1.pdf")).isEqualTo("tenants/tenant-a/labels/1.pdf");
        assertThatThrownBy(() -> TenantScopedKeys.objectPath("../tenant-b")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tenantKeysAreValidated() {
        assertThatThrownBy(() -> TenantKey.of("Tenant A")).isInstanceOf(IllegalArgumentException.class);
        assertThat(TenantPartition.unauthenticated().tenantIdOrNull()).isNull();
        assertThat(TenantPartition.of(TenantKey.of("tenant-a")).tenantIdOrNull()).isEqualTo("tenant-a");
    }
}

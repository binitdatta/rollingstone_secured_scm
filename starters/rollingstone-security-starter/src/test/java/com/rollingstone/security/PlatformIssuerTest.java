package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rollingstone.security.testapp.SecurityTestApplication;
import com.rollingstone.security.testapp.TestIssuer;
import com.rollingstone.security.token.ConfiguredTrustedIssuerRegistry;
import com.rollingstone.security.token.TrustedIssuer;

/**
 * DEV-12 point 2: the tenant-less platform realm is trusted only by platform endpoints, its tokens never carry a
 * tenant, and tenant tokens are refused there. Phase 3a AC3 at the starter level.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2, §6 AC3; DEV-03, DEV-12; FEDRAMP §5 "Token validation".
 */
@SpringBootTest(classes = SecurityTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformIssuerTest {

    static final String AUDIENCE = "rollingstone-test-service";
    static final TestIssuer TENANT_A = new TestIssuer("tenant-a");
    static final TestIssuer PLATFORM = new TestIssuer("platform");

    @DynamicPropertySource
    static void issuers(DynamicPropertyRegistry registry) {
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", TENANT_A::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", TENANT_A::issuer);
        registry.add("rollingstone.security.platform-issuer-uri", PLATFORM::issuer);
    }

    @AfterAll
    static void stopIssuers() {
        TENANT_A.close();
        PLATFORM.close();
    }

    @LocalServerPort
    int port;

    final HttpClient http = HttpClient.newHttpClient();

    static String platformToken(String... roles) {
        return PLATFORM.token(AUDIENCE, "openid", claims -> claims.claim("tenant", null).claim("actor_type", "human")
                .claim("realm_access", Map.of("roles", List.of(roles))));
    }

    @Test
    void aPlatformOperatorReachesPlatformEndpointsWithNoTenant() throws Exception {
        HttpResponse<String> response = get("/v1/platform/test/whoami", platformToken("platform-operator"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"tenant\":null");
    }

    @Test
    void platformTokensAreRefusedByTenantEndpointsWithoutAnyKeyFetch() throws Exception {
        int before = PLATFORM.requestCount();
        String token = PLATFORM.token(AUDIENCE, "inventory.read", claims -> claims.claim("tenant", null));
        assertThat(get("/v1/test/whoami", token).statusCode()).isEqualTo(401);
        assertThat(PLATFORM.requestCount()).isEqualTo(before);
    }

    @Test
    void tenantTokensAreRefusedByPlatformEndpointsEvenWithThePlatformRoleName() throws Exception {
        int before = TENANT_A.requestCount();
        String token = TENANT_A.token(AUDIENCE, "inventory.read",
                claims -> claims.claim("realm_access", Map.of("roles", List.of("platform-operator"))));
        assertThat(get("/v1/platform/test/whoami", token).statusCode()).isEqualTo(401);
        assertThat(get("/v1/platform/../platform/test/whoami", token).statusCode()).isIn(400, 401);
        assertThat(TENANT_A.requestCount()).isEqualTo(before);
    }

    @Test
    void aPlatformTokenNamingATenantIsRefused() throws Exception {
        String token = PLATFORM.token(AUDIENCE, "openid", claims -> claims.claim("tenant", "tenant-a")
                .claim("realm_access", Map.of("roles", List.of("platform-operator"))));
        assertThat(get("/v1/platform/test/whoami", token).statusCode()).isEqualTo(401);
    }

    @Test
    void platformAccessStillNeedsThePlatformRole() throws Exception {
        assertThat(get("/v1/platform/test/whoami", platformToken()).statusCode()).isEqualTo(403);
    }

    @Test
    void theTenantAllowlistNeverHoldsThePlatformRealm() {
        assertThatThrownBy(() -> TrustedIssuer.keycloak("platform", PLATFORM.issuer()))
                .hasMessageContaining("reserved");
        assertThatThrownBy(() -> new ConfiguredTrustedIssuerRegistry(List.of(TrustedIssuer.platform(PLATFORM.issuer()))))
                .hasMessageContaining("never a tenant issuer");
        assertThatThrownBy(() -> TrustedIssuer.platform(TENANT_A.issuer())).hasMessageContaining("rollingstone-platform");
    }

    HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}

package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.dpop.DefaultDPoPProofFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rollingstone.security.testapp.SecurityTestApplication;
import com.rollingstone.security.testapp.TestIssuer;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.SecurityOutcomeListener;

/**
 * DEV-03 multi-issuer validation, DEV-05 DPoP binding, FEDRAMP §5 deny-by-default and sanitized errors, FEDRAMP §8
 * tenant from the validated issuer only. Phase 2 AC5 and AC6 at the starter level.
 */
@SpringBootTest(classes = { SecurityTestApplication.class, MultiIssuerResourceServerTest.RecordingConfig.class },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MultiIssuerResourceServerTest {

    static final String AUDIENCE = "rollingstone-test-service";
    static final TestIssuer TENANT_A = new TestIssuer("tenant-a");
    static final TestIssuer TENANT_B = new TestIssuer("tenant-b");
    /** Same realm name as tenant A, different host: not on the allowlist. */
    static final TestIssuer UNTRUSTED = new TestIssuer("tenant-a");

    @DynamicPropertySource
    static void trustedIssuers(DynamicPropertyRegistry registry) {
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", TENANT_A::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", TENANT_A::issuer);
        registry.add("rollingstone.security.trusted-issuers[1].tenant-key", TENANT_B::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[1].issuer-uri", TENANT_B::issuer);
    }

    @AfterAll
    static void stopIssuers() {
        TENANT_A.close();
        TENANT_B.close();
        UNTRUSTED.close();
    }

    @LocalServerPort
    int port;

    @LocalManagementPort
    int managementPort;

    @Autowired
    RecordingListener recorder;

    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        recorder.events.clear();
    }

    // ---- DEV-03: trusted issuers, tenant from the issuer ----

    @Test
    void validTokenIsAcceptedAndTenantComesFromTheIssuerNotTheHeader() throws Exception {
        String token = TENANT_A.token(AUDIENCE, "inventory.read", c -> { });
        HttpResponse<String> response = get("/v1/test/whoami", "Bearer " + token, Map.of("X-Tenant-ID", "tenant-b"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"tenant\":\"tenant-a\"").contains("\"actorType\":\"service\"");
        assertThat(recorder.events).contains("success:tenant-a");

        HttpResponse<String> other = get("/v1/test/whoami", "Bearer " + TENANT_B.token(AUDIENCE, "inventory.read", c -> { }),
                Map.of("X-Tenant-ID", "tenant-a"));
        assertThat(other.body()).contains("\"tenant\":\"tenant-b\"");
    }

    @Test
    void unknownIssuerIsRejectedWithoutAnyOutboundCall() throws Exception {
        int before = UNTRUSTED.requestCount();
        String token = UNTRUSTED.token(AUDIENCE, "inventory.read", c -> { });
        HttpResponse<String> response = get("/v1/test/whoami", "Bearer " + token, Map.of());
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(UNTRUSTED.requestCount()).isEqualTo(before);
        assertThat(recorder.events).anyMatch(event -> event.startsWith("failure:"));
    }

    @Test
    void forgedTokenClaimingATrustedIssuerFailsSignatureValidation() throws Exception {
        String forged = UNTRUSTED.token(AUDIENCE, "inventory.read", c -> c.issuer(TENANT_A.issuer()));
        assertThat(get("/v1/test/whoami", "Bearer " + forged, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void wrongAudienceIsRejected() throws Exception {
        String token = TENANT_A.token("rollingstone-other-service", "inventory.read", c -> { });
        assertThat(get("/v1/test/whoami", "Bearer " + token, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void tenantClaimMustMatchTheIssuerRealm() throws Exception {
        String token = TENANT_A.token(AUDIENCE, "inventory.read", c -> c.claim("tenant", "tenant-b"));
        assertThat(get("/v1/test/whoami", "Bearer " + token, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        String token = TENANT_A.token(AUDIENCE, "inventory.read",
                c -> c.expirationTime(Date.from(Instant.now().minusSeconds(120))));
        assertThat(get("/v1/test/whoami", "Bearer " + token, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void tokensWithoutActorTypeOrThatAreNotAccessTokensAreRejected() throws Exception {
        String noActor = TENANT_A.token(AUDIENCE, "inventory.read", c -> c.claim("actor_type", null));
        String idToken = TENANT_A.token(AUDIENCE, "inventory.read", c -> c.claim("typ", "ID"));
        assertThat(get("/v1/test/whoami", "Bearer " + noActor, Map.of()).statusCode()).isEqualTo(401);
        assertThat(get("/v1/test/whoami", "Bearer " + idToken, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void unsignedAndHmacTokensAreRejected() throws Exception {
        JWTClaimsSet claims = TENANT_A.serviceToken(AUDIENCE, "inventory.read").build();
        String unsigned = new PlainJWT(claims).serialize();
        SignedJWT hmac = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        hmac.sign(new MACSigner("0123456789abcdef0123456789abcdef-test-only".getBytes()));
        assertThat(get("/v1/test/whoami", "Bearer " + unsigned, Map.of()).statusCode()).isEqualTo(401);
        assertThat(get("/v1/test/whoami", "Bearer " + hmac.serialize(), Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void ps256TokensAreAccepted() throws Exception {
        String token = TENANT_A.sign(TENANT_A.serviceToken(AUDIENCE, "inventory.read").build(), JWSAlgorithm.PS256);
        assertThat(get("/v1/test/whoami", "Bearer " + token, Map.of()).statusCode()).isEqualTo(200);
    }

    // ---- FEDRAMP §5: deny by default, sanitized errors, headers ----

    @Test
    void missingTokenIsA401ProblemWithBearerChallenge() throws Exception {
        HttpResponse<String> response = get("/v1/test/whoami", null, Map.of());
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(v -> assertThat(v).startsWith("Bearer"));
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json;charset=UTF-8");
        assertThat(response.body()).contains("\"status\":401");
    }

    @Test
    void missingScopeIsA403ProblemAndIsReported() throws Exception {
        String token = TENANT_A.token(AUDIENCE, "inventory.receive", c -> { });
        HttpResponse<String> response = get("/v1/test/whoami", "Bearer " + token, Map.of());
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("\"status\":403");
        assertThat(recorder.events).contains("denied:tenant-a");
    }

    @Test
    void unexpectedErrorsAreSanitized() throws Exception {
        HttpResponse<String> response = get("/v1/test/boom",
                "Bearer " + TENANT_A.token(AUDIENCE, "inventory.read", c -> { }), Map.of());
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("jdbc").doesNotContain("internal detail")
                .doesNotContain("Exception").doesNotContain("at com.");
    }

    @Test
    void securityHeadersAndCorrelationIdArePresent() throws Exception {
        HttpResponse<String> response = get("/v1/test/whoami",
                "Bearer " + TENANT_A.token(AUDIENCE, "inventory.read", c -> { }),
                Map.of("X-Correlation-ID", "corr-12345678"));
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(response.headers().firstValue("X-Frame-Options")).hasValue("DENY");
        assertThat(response.headers().firstValue("Content-Security-Policy")).hasValue("default-src 'none'; frame-ancestors 'none'");
        assertThat(response.headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
        assertThat(response.headers().firstValue("X-Correlation-ID")).hasValue("corr-12345678");

        HttpResponse<String> injected = get("/v1/test/whoami", null, Map.of("X-Correlation-ID", "bad value <script>"));
        assertThat(injected.headers().firstValue("X-Correlation-ID")).hasValueSatisfying(v -> assertThat(v).hasSize(36));
    }

    // ---- DEV-05: DPoP sender-constrained tokens ----

    @Test
    void dpopBoundTokenWithValidProofIsAccepted() throws Exception {
        ECKey deviceKey = new ECKeyGenerator(Curve.P_256).generate();
        String token = boundToken(deviceKey);
        HttpResponse<String> response = getDpop("/v1/test/whoami", token, proof(deviceKey, "GET", "/v1/test/whoami", token));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"authMethod\":\"jwt-dpop\"");
    }

    @Test
    void dpopBoundTokenPresentedAsBearerIsRejected() throws Exception {
        ECKey deviceKey = new ECKeyGenerator(Curve.P_256).generate();
        assertThat(get("/v1/test/whoami", "Bearer " + boundToken(deviceKey), Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void dpopProofFromAnotherKeyIsRejected() throws Exception {
        ECKey deviceKey = new ECKeyGenerator(Curve.P_256).generate();
        ECKey attackerKey = new ECKeyGenerator(Curve.P_256).generate();
        String token = boundToken(deviceKey);
        HttpResponse<String> response = getDpop("/v1/test/whoami", token, proof(attackerKey, "GET", "/v1/test/whoami", token));
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValueSatisfying(v -> assertThat(v).startsWith("DPoP"));
    }

    @Test
    void dpopProofForAnotherMethodOrUriIsRejected() throws Exception {
        ECKey deviceKey = new ECKeyGenerator(Curve.P_256).generate();
        String token = boundToken(deviceKey);
        assertThat(getDpop("/v1/test/whoami", token, proof(deviceKey, "POST", "/v1/test/whoami", token)).statusCode())
                .isEqualTo(401);
        assertThat(getDpop("/v1/test/whoami", token, proof(deviceKey, "GET", "/v1/other", token)).statusCode())
                .isEqualTo(401);
    }

    @Test
    void replayedDpopProofIsRejected() throws Exception {
        ECKey deviceKey = new ECKeyGenerator(Curve.P_256).generate();
        String token = boundToken(deviceKey);
        String proof = proof(deviceKey, "GET", "/v1/test/whoami", token);
        assertThat(getDpop("/v1/test/whoami", token, proof).statusCode()).isEqualTo(200);
        assertThat(getDpop("/v1/test/whoami", token, proof).statusCode()).isEqualTo(401);
    }

    @Test
    void dpopSchemeWithAnUnboundTokenIsRejected() throws Exception {
        ECKey deviceKey = new ECKeyGenerator(Curve.P_256).generate();
        String token = TENANT_A.token(AUDIENCE, "inventory.read", c -> { });
        assertThat(getDpop("/v1/test/whoami", token, proof(deviceKey, "GET", "/v1/test/whoami", token)).statusCode())
                .isEqualTo(401);
    }

    // ---- FEDRAMP §5: private management port ----

    @Test
    void actuatorIsOnlyOnThePrivateManagementPort() throws Exception {
        assertThat(send(HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/health")))
                .statusCode()).isEqualTo(200);
        assertThat(send(HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/prometheus")))
                .statusCode()).isEqualTo(200);
        assertThat(send(HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/env")))
                .statusCode()).isNotEqualTo(200);
        assertThat(get("/actuator/health", null, Map.of()).statusCode()).isNotEqualTo(200);
    }

    // ---- helpers ----

    private String boundToken(ECKey deviceKey) throws Exception {
        String jkt = deviceKey.computeThumbprint().toString();
        return TENANT_A.token(AUDIENCE, "inventory.read", c -> c.claim("typ", "DPoP").claim("cnf", Map.of("jkt", jkt)));
    }

    private String proof(ECKey key, String method, String path, String accessToken) throws Exception {
        return new DefaultDPoPProofFactory(key, JWSAlgorithm.ES256)
                .createDPoPJWT(method, URI.create("http://localhost:" + port + path),
                        new com.nimbusds.oauth2.sdk.token.DPoPAccessToken(accessToken))
                .serialize();
    }

    private HttpResponse<String> getDpop(String path, String token, String proof) throws Exception {
        return get(path, "DPoP " + token, Map.of("DPoP", proof));
    }

    private HttpResponse<String> get(String path, String authorization, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        headers.forEach(builder::header);
        return send(builder);
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @TestConfiguration
    static class RecordingConfig {

        @Bean
        RecordingListener recordingListener() {
            return new RecordingListener();
        }
    }

    static class RecordingListener implements SecurityOutcomeListener {

        final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void authenticationSucceeded(HttpServletRequest request, RollingstoneAuthenticationToken authentication) {
            events.add("success:" + authentication.rollingstonePrincipal().tenantKey());
        }

        @Override
        public void authenticationFailed(HttpServletRequest request, AuthenticationException exception) {
            events.add("failure:" + exception.getClass().getSimpleName());
        }

        @Override
        public void accessDenied(HttpServletRequest request, Authentication authentication, AccessDeniedException exception) {
            events.add("denied:" + ((RollingstoneAuthenticationToken) authentication).rollingstonePrincipal().tenantKey());
        }
    }
}

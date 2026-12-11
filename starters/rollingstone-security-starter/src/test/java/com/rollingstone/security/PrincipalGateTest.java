package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rollingstone.security.testapp.SecurityTestApplication;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.SecurityOutcomeListener;
import com.rollingstone.security.web.PrincipalGate;
import com.rollingstone.security.testapp.TestIssuer;

import jakarta.servlet.http.HttpServletRequest;

/**
 * A {@link PrincipalGate} refuses a caller whose token is still valid, before any authorization: 401, reported to the
 * outcome listeners (audit) with the caller and the reason. A failing gate refuses (fail closed). This is how a user
 * disabled since their token was issued is denied on the next request (ADR-0006 §3).
 *
 * <p>Implements: ADR-0006 §3; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3, §6 AC6; FEDRAMP §4, §10.
 */
@SpringBootTest(classes = { SecurityTestApplication.class, PrincipalGateTest.Gates.class },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PrincipalGateTest {

    static final String AUDIENCE = "rollingstone-test-service";
    static final TestIssuer TENANT_A = new TestIssuer("tenant-a");
    static final List<String> REFUSALS = new CopyOnWriteArrayList<>();

    @TestConfiguration
    static class Gates {

        @Bean
        PrincipalGate disabledUsers() {
            return principal -> principal.subject().startsWith("disabled-") ? Optional.of("user-disabled")
                    : Optional.empty();
        }

        @Bean
        PrincipalGate brokenGate() {
            return principal -> {
                if (principal.subject().startsWith("broken-")) {
                    throw new IllegalStateException("store unavailable");
                }
                return Optional.empty();
            };
        }

        @Bean
        SecurityOutcomeListener refusals() {
            return new SecurityOutcomeListener() {
                @Override
                public void principalRefused(HttpServletRequest request, RollingstoneAuthenticationToken authentication,
                        String reason) {
                    REFUSALS.add(authentication.rollingstonePrincipal().subject() + ":" + reason);
                }
            };
        }
    }

    @DynamicPropertySource
    static void issuers(DynamicPropertyRegistry registry) {
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", TENANT_A::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", TENANT_A::issuer);
    }

    @AfterAll
    static void stopIssuer() {
        TENANT_A.close();
    }

    @LocalServerPort
    int port;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void aRefusedCallerGets401AndTheRefusalNamesThem() throws Exception {
        assertThat(get("/v1/test/whoami", token("active-1")).statusCode()).isEqualTo(200);

        HttpResponse<String> refused = get("/v1/test/whoami", token("disabled-1"));
        assertThat(refused.statusCode()).isEqualTo(401);
        assertThat(refused.body()).doesNotContain("disabled").doesNotContain("user-disabled");
        assertThat(REFUSALS).contains("disabled-1:user-disabled");
    }

    @Test
    void aFailingGateRefuses() throws Exception {
        assertThat(get("/v1/test/whoami", token("broken-1")).statusCode()).isEqualTo(401);
        assertThat(REFUSALS).contains("broken-1:gate-failure");
    }

    private static String token(String subject) {
        return TENANT_A.token(AUDIENCE, "inventory.read", claims -> claims.subject(subject).claim("actor_type", "human"));
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}

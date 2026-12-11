package com.rollingstone.tenantservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalManagementPort;

import tools.jackson.databind.JsonNode;

/**
 * The service's own /actuator/jwks, exactly as Keycloak fetches it: on the management port, without a token, holding
 * the public half of the configured workload key and nothing private. The other ITs register the key with Keycloak
 * through the test kit, so this test is what proves the service itself publishes it.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 (D7), §3.1; DEV-04, DEV-12.
 */
class WorkloadJwksIT extends TenantServiceITBase {

    @LocalManagementPort
    int managementPort;

    @Test
    void keycloakCanFetchThePublicWorkloadKeyWithoutAToken() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://localhost:" + managementPort + "/actuator/jwks")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode key = JSON.readTree(response.body()).path("keys").get(0);
        assertThat(key.path("kty").asString()).isEqualTo("RSA");
        assertThat(key.path("kid").asString()).isEqualTo(serviceKeyId());
        assertThat(key.has("d") || key.has("p") || key.has("q")).as("no private parts").isFalse();
    }
}

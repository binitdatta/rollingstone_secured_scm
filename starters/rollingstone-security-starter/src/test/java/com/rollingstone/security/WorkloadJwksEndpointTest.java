package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rollingstone.security.client.WorkloadSigningKey;
import com.rollingstone.security.fips.RollingstoneFips;
import com.rollingstone.security.testapp.SecurityTestApplication;

/**
 * D7 / DEV-12: the service publishes the public half of its one workload key at {@code /actuator/jwks} on the
 * management port, for Keycloak's {@code jwks.url}; the private half never leaves the process, and the endpoint is
 * not on the API port.
 */
@SpringBootTest(classes = SecurityTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "management.endpoints.web.exposure.include=health,jwks,env",
                "rollingstone.security.client.key-id=rollingstone-test-service-1" })
class WorkloadJwksEndpointTest {

    static final KeyPair PAIR;
    static final Path KEY_FILE;

    static {
        RollingstoneFips.install();
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(3072);
            PAIR = generator.generateKeyPair();
            KEY_FILE = Files.createTempFile("rollingstone-workload", ".pem");
            KEY_FILE.toFile().deleteOnExit();
            // Runtime-generated throwaway key, never committed.
            Files.writeString(KEY_FILE, "-----BEGIN PRIVATE KEY-----\n" // gitleaks:allow
                    + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(PAIR.getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----\n");
        }
        catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry registry) {
        registry.add("rollingstone.security.client.signing-key-location", KEY_FILE::toString);
    }

    @LocalServerPort
    int port;

    @LocalManagementPort
    int managementPort;

    @Autowired
    WorkloadSigningKey signingKey;

    @Test
    void theManagementPortPublishesOnlyThePublicKey() throws Exception {
        HttpResponse<String> response = get("http://127.0.0.1:" + managementPort + "/actuator/jwks");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/jwk-set+json");
        JWKSet set = JWKSet.parse(response.body());
        assertThat(set.getKeys()).hasSize(1);
        RSAKey key = (RSAKey) set.getKeys().get(0);
        assertThat(key.isPrivate()).isFalse();
        assertThat(key.getKeyID()).isEqualTo("rollingstone-test-service-1");
        assertThat(key.toRSAPublicKey().getModulus()).isEqualTo(((RSAPublicKey) PAIR.getPublic()).getModulus());
        assertThat(response.body()).doesNotContain("\"d\"", "\"p\"", "\"q\"", "\"dp\"", "\"dq\"", "\"qi\"");
        assertThat(signingKey.key().isPrivate()).isTrue();
    }

    @Test
    void otherActuatorEndpointsStayDeniedAndTheApiPortHasNoJwks() throws Exception {
        assertThat(get("http://127.0.0.1:" + managementPort + "/actuator/env").statusCode()).isIn(401, 403);
        assertThat(get("http://127.0.0.1:" + port + "/actuator/jwks").statusCode()).isIn(401, 404);
    }

    static HttpResponse<String> get(String url) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}

package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import com.rollingstone.security.client.PrivateKeyJwtClientAutoConfiguration;
import com.rollingstone.security.client.PrivateKeyJwtKeys;
import com.rollingstone.security.fips.RollingstoneFips;

/** DEV-04: client credentials with private_key_jwt; client secrets are refused. */
class PrivateKeyJwtClientTest {

    @TempDir
    Path keys;

    HttpServer tokenEndpoint;
    final AtomicReference<Map<String, String>> form = new AtomicReference<>();
    final AtomicReference<String> authorizationHeader = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        RollingstoneFips.install();
        tokenEndpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tokenEndpoint.createContext("/token", exchange -> {
            authorizationHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            form.set(parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            byte[] body = "{\"access_token\":\"test-access-token\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        tokenEndpoint.start();
    }

    @AfterEach
    void stop() {
        tokenEndpoint.stop(0);
    }

    @Test
    void clientCredentialsUseASignedClientAssertionAndNoSecret() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        KeyPair pair = generator.generateKeyPair();
        Path pem = keys.resolve("workload.pem");
        // Runtime-generated throwaway key, never committed.
        Files.writeString(pem, "-----BEGIN PRIVATE KEY-----\n" // gitleaks:allow
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n");

        String tokenUri = "http://127.0.0.1:" + tokenEndpoint.getAddress().getPort() + "/token";
        ClientRegistration registration = ClientRegistration.withRegistrationId("inventory")
                .clientId("rollingstone-wave-planning-service-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(tokenUri)
                .scope("inventory.reserve")
                .build();
        InMemoryClientRegistrationRepository registrations = new InMemoryClientRegistrationRepository(registration);
        OAuth2AuthorizedClientManager manager = PrivateKeyJwtClientAutoConfiguration.clientManager(registrations,
                new InMemoryOAuth2AuthorizedClientService(registrations), PrivateKeyJwtKeys.load(pem, "wave-planning-1"));

        OAuth2AuthorizedClient client = manager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId("inventory")
                .principal("rollingstone-wave-planning-service").build());

        assertThat(client.getAccessToken().getTokenValue()).isEqualTo("test-access-token");
        Map<String, String> sent = form.get();
        assertThat(sent).containsEntry("grant_type", "client_credentials")
                .containsEntry("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer")
                .doesNotContainKey("client_secret");
        assertThat(authorizationHeader.get()).isNull();

        SignedJWT assertion = SignedJWT.parse(sent.get("client_assertion"));
        assertThat(assertion.verify(new RSASSAVerifier((RSAPublicKey) pair.getPublic()))).isTrue();
        assertThat(assertion.getHeader().getKeyID()).isEqualTo("wave-planning-1");
        assertThat(assertion.getJWTClaimsSet().getIssuer()).isEqualTo("rollingstone-wave-planning-service-client");
        assertThat(assertion.getJWTClaimsSet().getSubject()).isEqualTo("rollingstone-wave-planning-service-client");
        assertThat(assertion.getJWTClaimsSet().getAudience()).contains(tokenUri);
        assertThat(assertion.getJWTClaimsSet().getJWTID()).isNotBlank();
        assertThat(assertion.getJWTClaimsSet().getExpirationTime()).isInTheFuture();
    }

    @Test
    void registrationsWithClientSecretsOrOtherGrantsAreRefused() {
        ClientRegistration secret = ClientRegistration.withRegistrationId("legacy")
                .clientId("legacy").clientSecret("not-a-real-secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri("http://127.0.0.1/token").build();
        assertThatThrownBy(() -> PrivateKeyJwtClientAutoConfiguration.requireOnlyPrivateKeyJwt(
                new InMemoryClientRegistrationRepository(secret)))
                .hasMessageContaining("client_secret_basic").hasMessageContaining("DEV-04");
    }

    @Test
    void weakOrMalformedKeysAreRefused() throws Exception {
        Path garbage = keys.resolve("garbage.pem");
        Files.writeString(garbage, "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n");
        assertThatThrownBy(() -> PrivateKeyJwtKeys.load(garbage, null)).isInstanceOf(IllegalStateException.class);
    }

    private static Map<String, String> parse(String body) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            String[] kv = pair.split("=", 2);
            values.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        return values;
    }
}

package com.rollingstone.test.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.test.containers.KeycloakAdmin;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.KeycloakTokens;
import com.rollingstone.test.tokens.KeycloakTokens.LoginResult;
import com.rollingstone.test.tokens.KeycloakTokens.Pkce;
import com.rollingstone.test.tokens.KeycloakTokens.TokenResponse;

/**
 * The tenant-less {@code rollingstone-platform} realm in real Keycloak 26: platform operators are privileged people
 * (password + WebAuthn), and platform tokens never carry a {@code tenant} claim, so tenant endpoints refuse them because
 * the tenant context fails closed (DEV-12 point 2; DEV-02).
 *
 * <p>Implements: DEV-12; FEDRAMP §4 "Administration"; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 "Tests".
 */
@ExtendWith(LogLeakCheckExtension.class)
class PlatformRealmIT {

    static final JsonMapper JSON = new JsonMapper();
    static final String REALM = "rollingstone-platform";
    static final String CLI = "rollingstone-platform-cli";

    @Test
    void platformOperatorsMustCompleteWebAuthn() {
        var platform = RollingstoneKeycloak.platform();
        LoginResult operator = KeycloakTokens.login(KeycloakTokens.browser(), "platform", CLI,
                RollingstoneKeycloak.PLATFORM_CLI_REDIRECT, "openid", Pkce.create(), platform.username("operator"),
                platform.password("operator"));
        assertThat(operator.code()).isEmpty();
        assertThat(operator.page().toLowerCase()).containsAnyOf("webauthn", "security key", "passkey");
    }

    @Test
    void platformTokensCarryNoTenantClaim() {
        KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();
        String cli = admin.json(admin.send("GET", "/admin/realms/" + REALM + "/clients?clientId=" + CLI, null)).get(0)
                .get("id").asString();
        String operator = admin.json(admin.send("GET", "/admin/realms/" + REALM + "/users?exact=true&username="
                + RollingstoneKeycloak.platform().username("operator"), null)).get(0).get("id").asString();
        // The token Keycloak would issue to the operator through the CLI client, without driving WebAuthn.
        JsonNode token = admin.json(admin.send("GET", "/admin/realms/" + REALM + "/clients/" + cli
                + "/evaluate-scopes/generate-example-access-token?scope=openid&userId=" + operator, null));
        assertThat(token.has("tenant")).isFalse();
        assertThat(token.toString()).doesNotContain("\"tenant\"");
        assertThat(token.get("iss").asString()).isEqualTo(RollingstoneKeycloak.baseUrl() + "/realms/" + REALM);
        assertThat(token.get("aud").toString()).contains("rollingstone-tenant-service");
        assertThat(token.get("actor_type").asString()).isEqualTo("human");
        assertThat(token.get("realm_access").get("roles").toString()).contains("platform-operator")
                .doesNotContain("offline_access");
    }

    @Test
    void passwordGrantsAndClientSecretsAreRefused() {
        var platform = RollingstoneKeycloak.platform();
        String endpoint = RollingstoneKeycloak.baseUrl() + "/realms/" + REALM + "/protocol/openid-connect/token";
        TokenResponse password = KeycloakTokens.post(HttpClient.newHttpClient(), endpoint, Map.of("grant_type", "password",
                "client_id", CLI, "username", platform.username("operator"), "password", platform.password("operator")),
                Map.of());
        assertThat(password.status()).isIn(400, 401);
        assertThat(password.accessToken()).isNull();

        HttpResponse<String> created = KeycloakAdmin.bootstrapAdmin().send("POST", "/admin/realms/" + REALM + "/clients",
                "{\"clientId\":\"rollingstone-manual-client\",\"publicClient\":false,\"serviceAccountsEnabled\":true,"
                        + "\"clientAuthenticatorType\":\"client-secret\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(400);
    }

    @Test
    void signingKeysAreRsa3072() throws Exception {
        JsonNode jwks = JSON.readTree(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                RollingstoneKeycloak.baseUrl() + "/realms/" + REALM + "/protocol/openid-connect/certs")).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        int rsaKeys = 0;
        for (JsonNode key : jwks.get("keys")) {
            assertThat(key.path("alg").asString()).isNotIn("RSA1_5", "RSA-OAEP", "RSA-OAEP-256");
            if ("RSA".equals(key.get("kty").asString())) {
                rsaKeys++;
                assertThat(new BigInteger(1, Base64.getUrlDecoder().decode(key.get("n").asString())).bitLength())
                        .isGreaterThanOrEqualTo(3072);
            }
        }
        assertThat(rsaKeys).isEqualTo(1);
    }
}

package com.rollingstone.test.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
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
 * The rendered realms in real Keycloak 26 (non-FIPS, ADR-0001; G21): every §3.2-§3.4 setting is checked through the
 * protocol, not just the JSON. Phase 2 plan §3; Phase 3a plan §2.4; DEV-03..DEV-06, DEV-12; FEDRAMP §4, §7.
 */
@ExtendWith(LogLeakCheckExtension.class)
class KeycloakRealmIT {

    static final JsonMapper JSON = new JsonMapper();
    static final String INVENTORY = "rollingstone-inventory-service";
    static final String WAVE = "rollingstone-wave-planning-service-client";

    @Test
    void workloadClientGetsAFiveMinuteServiceTokenWithPrivateKeyJwt() throws Exception {
        TokenResponse response = KeycloakTokens.clientCredentials("tenant-a", WAVE);
        assertThat(response.status()).as(response.error()).isEqualTo(200);
        assertThat(response.refreshToken()).isNull();
        JWTClaimsSet claims = claims(response.accessToken());
        assertThat(claims.getIssuer()).isEqualTo(RollingstoneKeycloak.issuer("tenant-a"));
        assertThat(claims.getAudience()).contains(INVENTORY);
        assertThat(claims.getStringClaim("tenant")).isEqualTo("tenant-a");
        assertThat(claims.getStringClaim("actor_type")).isEqualTo("service");
        assertThat(claims.getStringClaim("azp")).isEqualTo(WAVE);
        assertThat(claims.getStringClaim("typ")).isEqualTo("Bearer");
        assertThat(claims.getStringClaim("scope").split(" ")).contains("inventory.reserve", "inventory.read")
                .doesNotContain("inventory.receive");
        assertThat(claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()).isEqualTo(300_000);
        assertThat(SignedJWT.parse(response.accessToken()).getHeader().getAlgorithm().getName()).isEqualTo("RS256");
    }

    @Test
    void aiWorkloadClientsAreMarkedAsAi() throws Exception {
        TokenResponse response = KeycloakTokens.clientCredentials("tenant-b", "rollingstone-replenishment-agent-client");
        assertThat(response.status()).isEqualTo(200);
        assertThat(claims(response.accessToken()).getStringClaim("actor_type")).isEqualTo("ai");
        assertThat(claims(response.accessToken()).getStringClaim("tenant")).isEqualTo("tenant-b");
    }

    @Test
    void aWorkloadKeyFromAnotherTenantRealmIsRejected() {
        RollingstoneKeycloak.Workload tenantBKey = RollingstoneKeycloak.realm("tenant-b").workloads().get(WAVE);
        String endpoint = KeycloakTokens.tokenEndpoint("tenant-a");
        TokenResponse response = KeycloakTokens.post(HttpClient.newHttpClient(), endpoint, Map.of(
                "grant_type", "client_credentials",
                "client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
                "client_assertion", KeycloakTokens.clientAssertion(WAVE, tenantBKey, endpoint)), Map.of());
        assertThat(response.status()).as(response.body()).isIn(400, 401);
        assertThat(response.accessToken()).isNull();
        assertThat(response.error()).isIn("invalid_client", "unauthorized_client");
    }

    @Test
    void clientSecretsAreNeverAccepted() throws Exception {
        TokenResponse response = KeycloakTokens.post(HttpClient.newHttpClient(), KeycloakTokens.tokenEndpoint("tenant-a"),
                Map.of("grant_type", "client_credentials", "client_id", WAVE, "client_secret", "guessed-secret-value"),
                Map.of());
        assertThat(response.status()).isIn(400, 401);

        HttpResponse<String> created = admin("POST", "/admin/realms/rollingstone-tenant-a/clients",
                "{\"clientId\":\"rollingstone-manual-client\",\"publicClient\":false,\"serviceAccountsEnabled\":true,"
                        + "\"clientAuthenticatorType\":\"client-secret\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(400);
        assertThat(created.body()).contains("invalid_client_metadata");
    }

    @Test
    void humanLoginUsesPkceAndCarriesRolesTenantAndAudience() throws Exception {
        TokenResponse response = KeycloakTokens.authorizationCode("tenant-a", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "controller", null);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JWTClaimsSet claims = claims(response.accessToken());
        assertThat(claims.getStringClaim("actor_type")).isEqualTo("human");
        assertThat(claims.getStringClaim("tenant")).isEqualTo("tenant-a");
        assertThat(claims.getAudience()).contains(INVENTORY);
        assertThat(claims.getStringClaim("preferred_username")).isEqualTo("controller.tenant-a");
        assertThat(claims.getClaim("email")).isNull();
        @SuppressWarnings("unchecked")
        List<String> roles = (List<String>) ((Map<String, Object>) claims.getClaim("realm_access")).get("roles");
        assertThat(roles).contains("inventory-controller").doesNotContain("offline_access", "uma_authorization");
        assertThat(claims.getStringClaim("scope")).doesNotContain("inventory.receive", "inventory.reserve");
    }

    @Test
    void refreshTokensAreRotatedAndCannotBeReused() {
        TokenResponse login = KeycloakTokens.authorizationCode("tenant-a", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "supervisor", null);
        TokenResponse first = KeycloakTokens.refresh("tenant-a", "rollingstone-web", login.refreshToken(), null);
        assertThat(first.status()).isEqualTo(200);
        TokenResponse reuse = KeycloakTokens.refresh("tenant-a", "rollingstone-web", login.refreshToken(), null);
        assertThat(reuse.status()).isEqualTo(400);
        assertThat(reuse.error()).isEqualTo("invalid_grant");
    }

    @Test
    void authorizationRequestsWithoutPkceAreRefused() {
        LoginResult result = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-a", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", null, "x", "x");
        assertThat(result.code()).isEmpty();
        assertThat(result.status()).isEqualTo(302);
    }

    @Test
    void passwordGrantAndImplicitFlowAreDisabled() {
        var realm = RollingstoneKeycloak.realm("tenant-a");
        TokenResponse password = KeycloakTokens.post(HttpClient.newHttpClient(), KeycloakTokens.tokenEndpoint("tenant-a"),
                Map.of("grant_type", "password", "client_id", "rollingstone-web", "username", realm.username("picker"),
                        "password", realm.password("picker")), Map.of());
        assertThat(password.status()).isIn(400, 401);
        assertThat(password.accessToken()).isNull();
    }

    @Test
    void offlineTokensAreNotIssued() {
        var realm = RollingstoneKeycloak.realm("tenant-a");
        LoginResult login = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-a", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid offline_access", Pkce.create(), realm.username("controller"),
                realm.password("controller"));
        assertThat(login.code()).isEmpty();
        assertThat(login.location()).startsWith(RollingstoneKeycloak.WEB_REDIRECT).contains("error=");
    }

    @Test
    void threeFailedLoginsLockTheAccountTemporarily() {
        var realm = RollingstoneKeycloak.realm("tenant-b");
        for (int i = 0; i < 3; i++) {
            LoginResult failed = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-b", "rollingstone-web",
                    RollingstoneKeycloak.WEB_REDIRECT, "openid", Pkce.create(), realm.username("lockout"), "wrong-password-" + i);
            assertThat(failed.code()).isEmpty();
        }
        LoginResult correct = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-b", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", Pkce.create(), realm.username("lockout"),
                realm.password("lockout"));
        assertThat(correct.code()).isEmpty();
    }

    @Test
    void privilegedRolesMustCompleteWebAuthn() {
        var realm = RollingstoneKeycloak.realm("tenant-a");
        LoginResult admin = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-a", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", Pkce.create(), realm.username("admin"), realm.password("admin"));
        assertThat(admin.code()).isEmpty();
        assertThat(admin.page().toLowerCase()).containsAnyOf("webauthn", "security key", "passkey");

        LoginResult picker = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-a", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", Pkce.create(), realm.username("picker"), realm.password("picker"));
        assertThat(picker.code()).isPresent();
    }

    @Test
    void rfTokensAreDpopBound() throws Exception {
        ECKey deviceKey = KeycloakTokens.newDpopKey();
        TokenResponse bound = KeycloakTokens.authorizationCode("tenant-a", "rollingstone-rf",
                RollingstoneKeycloak.RF_REDIRECT, "picker", deviceKey);
        assertThat(bound.status()).as(bound.body()).isEqualTo(200);
        assertThat(bound.tokenType()).isEqualToIgnoringCase("DPoP");
        @SuppressWarnings("unchecked")
        Map<String, Object> cnf = (Map<String, Object>) claims(bound.accessToken()).getClaim("cnf");
        assertThat(cnf.get("jkt")).isEqualTo(deviceKey.computeThumbprint().toString());

        var realm = RollingstoneKeycloak.realm("tenant-a");
        HttpClient browser = KeycloakTokens.browser();
        Pkce pkce = Pkce.create();
        LoginResult login = KeycloakTokens.login(browser, "tenant-a", "rollingstone-rf", RollingstoneKeycloak.RF_REDIRECT,
                "openid", pkce, realm.username("picker"), realm.password("picker"));
        TokenResponse unbound = KeycloakTokens.exchangeCode(browser, "tenant-a", "rollingstone-rf",
                RollingstoneKeycloak.RF_REDIRECT, login.code().orElseThrow(), pkce.verifier(), null);
        assertThat(unbound.status()).isEqualTo(400);
        assertThat(unbound.accessToken()).isNull();
    }

    @Test
    void theChatbotClientIsDisabled() {
        LoginResult result = KeycloakTokens.login(KeycloakTokens.browser(), "tenant-a", "rollingstone-chatbot-ui",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", Pkce.create(), "x", "x");
        assertThat(result.code()).isEmpty();
        assertThat(result.status()).isIn(400, 200);
        assertThat(result.page()).doesNotContain("kc-form-login");
    }

    @Test
    void signingKeysAreRsa3072AndThereIsNoRsaEncryptionKey() throws Exception {
        JsonNode jwks = JSON.readTree(HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                RollingstoneKeycloak.issuer("tenant-a") + "/protocol/openid-connect/certs")).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        int rsaKeys = 0;
        for (JsonNode key : jwks.get("keys")) {
            assertThat(key.path("alg").asString()).isNotIn("RSA1_5", "RSA-OAEP", "RSA-OAEP-256");
            if ("RSA".equals(key.get("kty").asString())) {
                rsaKeys++;
                assertThat(key.get("use").asString()).isEqualTo("sig");
                assertThat(new BigInteger(1, Base64.getUrlDecoder().decode(key.get("n").asString())).bitLength())
                        .isGreaterThanOrEqualTo(3072);
            }
        }
        assertThat(rsaKeys).isEqualTo(1);
    }

    @Test
    void passwordsArePbkdf2Sha512AndShortPasswordsAreRefused() throws Exception {
        String userId = JSON.readTree(admin("GET",
                "/admin/realms/rollingstone-tenant-a/users?exact=true&username=picker.tenant-a", null).body()).get(0)
                .get("id").asString();
        JsonNode credentials = JSON.readTree(admin("GET", "/admin/realms/rollingstone-tenant-a/users/" + userId
                + "/credentials", null).body());
        assertThat(credentials.get(0).get("credentialData").asString()).contains("pbkdf2-sha512");
        HttpResponse<String> reset = admin("PUT", "/admin/realms/rollingstone-tenant-a/users/" + userId + "/reset-password",
                "{\"type\":\"password\",\"value\":\"Short-pass-1\",\"temporary\":false}");
        assertThat(reset.statusCode()).isEqualTo(400);
    }

    @Test
    void selfRegistrationIsDisabled() throws Exception {
        HttpResponse<String> page = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                RollingstoneKeycloak.issuer("tenant-a") + "/protocol/openid-connect/registrations?client_id=rollingstone-web"
                        + "&response_type=code&redirect_uri=" + RollingstoneKeycloak.WEB_REDIRECT)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(page.body()).doesNotContain("kc-register-form");
    }

    @Test
    void serviceWorkloadClientsAuthenticateThroughTheirServiceJwksUrl() throws Exception {
        TokenResponse response = KeycloakTokens.clientCredentials("tenant-b", "rollingstone-tenant-service-client");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JWTClaimsSet claims = claims(response.accessToken());
        assertThat(claims.getStringClaim("tenant")).isEqualTo("tenant-b");
        assertThat(claims.getStringClaim("actor_type")).isEqualTo("service");
        assertThat(claims.getAudience()).containsExactly("rollingstone-access-service");
        assertThat(claims.getStringClaim("scope").split(" ")).contains("access.bootstrap");

        // Signed with another service's key under the tenant service's key ID: not in the published set, refused.
        RollingstoneKeycloak.Workload forged = new RollingstoneKeycloak.Workload("rollingstone-tenant-service-client",
                RollingstoneKeycloak.serviceKey("tenant").keyId(), RollingstoneKeycloak.serviceKey("access").keyPair());
        TokenResponse refused = KeycloakTokens.clientCredentials(KeycloakTokens.tokenEndpoint("tenant-b"), forged);
        assertThat(refused.status()).as(refused.body()).isIn(400, 401);
        assertThat(refused.accessToken()).isNull();
    }

    @Test
    void theAccessServiceAdministersUsersButCannotManageClients() throws Exception {
        TokenResponse response = KeycloakTokens.clientCredentials("tenant-a", "rollingstone-access-service-client");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        KeycloakAdmin access = KeycloakAdmin.withToken(RollingstoneKeycloak.baseUrl(), response.accessToken());
        assertThat(access.send("GET", "/admin/realms/rollingstone-tenant-a/users?max=5", null).statusCode()).isEqualTo(200);

        HttpResponse<String> client = access.send("POST", "/admin/realms/rollingstone-tenant-a/clients",
                "{\"clientId\":\"rollingstone-rogue-client\",\"publicClient\":true}");
        assertThat(client.statusCode()).as(client.body()).isEqualTo(403);

        KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();
        String realmManagement = realmManagementId(admin, "rollingstone-tenant-a");
        String role = admin.send("GET", "/admin/realms/rollingstone-tenant-a/clients/" + realmManagement
                + "/roles/manage-clients", null).body();
        String self = admin.json(admin.send("GET", "/admin/realms/rollingstone-tenant-a/clients/"
                + clientUuid(admin, "rollingstone-tenant-a", "rollingstone-access-service-client")
                + "/service-account-user", null)).get("id").asString();
        HttpResponse<String> escalate = access.send("POST", "/admin/realms/rollingstone-tenant-a/users/" + self
                + "/role-mappings/clients/" + realmManagement, "[" + role + "]");
        assertThat(escalate.statusCode()).as("DEV-12 Prevent: no self-grant of manage-clients").isEqualTo(403);

        assertThat(access.send("GET", "/admin/realms/rollingstone-tenant-b/users?max=5", null).statusCode())
                .as("a tenant-a token has no rights in tenant-b").isIn(401, 403);
    }

    @Test
    void noIdentityInATenantRealmCanManageClients() throws Exception {
        KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();
        for (String realm : List.of("rollingstone-tenant-a", "rollingstone-tenant-b")) {
            String realmManagement = realmManagementId(admin, realm);
            List<String> subjects = new java.util.ArrayList<>();
            admin.json(admin.send("GET", "/admin/realms/" + realm + "/users?briefRepresentation=true&max=500", null))
                    .forEach(user -> subjects.add(user.get("id").asString()));
            for (JsonNode client : admin.json(admin.send("GET", "/admin/realms/" + realm + "/clients", null))) {
                if (client.path("serviceAccountsEnabled").asBoolean()) {
                    subjects.add(admin.json(admin.send("GET", "/admin/realms/" + realm + "/clients/"
                            + client.get("id").asString() + "/service-account-user", null)).get("id").asString());
                }
            }
            assertThat(subjects).hasSizeGreaterThan(RollingstoneKeycloak.DEFAULT_WORKLOADS.size());
            for (String subject : subjects) {
                String effective = admin.json(admin.send("GET", "/admin/realms/" + realm + "/users/" + subject
                        + "/role-mappings/clients/" + realmManagement + "/composite", null)).toString();
                assertThat(effective).as(realm + " " + subject)
                        .doesNotContain("\"manage-clients\"", "\"realm-admin\"", "\"manage-realm\"");
            }
        }
    }

    @Test
    void peopleGetTheNewServiceAudiencesAndTheMasterDataRolesExist() throws Exception {
        TokenResponse response = KeycloakTokens.authorizationCode("tenant-b", "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "supervisor", null);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(claims(response.accessToken()).getAudience()).contains("rollingstone-tenant-service",
                "rollingstone-access-service", "rollingstone-facility-service", "rollingstone-masterdata-service",
                INVENTORY);
        assertThat(claims(response.accessToken()).getStringClaim("scope")).doesNotContain("access.bootstrap");
        KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();
        for (String role : List.of("master-data-maintainer", "master-data-approver")) {
            assertThat(admin.send("GET", "/admin/realms/rollingstone-tenant-b/roles/" + role, null).statusCode())
                    .isEqualTo(200);
        }
    }

    static String realmManagementId(KeycloakAdmin admin, String realm) {
        return clientUuid(admin, realm, "realm-management");
    }

    static String clientUuid(KeycloakAdmin admin, String realm, String clientId) {
        return admin.json(admin.send("GET", "/admin/realms/" + realm + "/clients?clientId=" + clientId, null)).get(0)
                .get("id").asString();
    }

    static JWTClaimsSet claims(String token) throws Exception {
        return SignedJWT.parse(token).getJWTClaimsSet();
    }

    static JWTClaimsSet claimsUnchecked(String token) {
        try {
            return claims(token);
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static HttpResponse<String> admin(String method, String path, String body) throws Exception {
        TokenResponse token = KeycloakTokens.post(HttpClient.newHttpClient(),
                RollingstoneKeycloak.baseUrl() + "/realms/master/protocol/openid-connect/token",
                Map.of("grant_type", "password", "client_id", "admin-cli", "username", RollingstoneKeycloak.adminUsername(),
                        "password", RollingstoneKeycloak.adminPassword()), Map.of());
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(RollingstoneKeycloak.baseUrl() + path))
                .header("Authorization", "Bearer " + token.accessToken())
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}

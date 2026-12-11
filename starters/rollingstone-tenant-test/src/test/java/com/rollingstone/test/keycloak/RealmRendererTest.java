package com.rollingstone.test.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.keycloak.RealmRenderer;
import com.rollingstone.keycloak.RealmRenderer.WorkloadClient;
import com.rollingstone.test.containers.RepositoryRoot;

/**
 * The tenant and platform realm templates render to valid JSON with the Phase 2 §3.2 settings (DEV-03, DEV-04, DEV-06,
 * DEV-12; FEDRAMP §4, §7) and the Phase 3a §2.4 additions.
 */
class RealmRendererTest {

    static final JsonMapper JSON = new JsonMapper();
    static final Map<String, String> JWKS_URLS = Map.of("tenant", "http://localhost:8093/actuator/jwks",
            "access", "http://localhost:8095/actuator/jwks");

    @Test
    void rendersAValidRealmWithEverySecuritySetting() throws Exception {
        JsonNode realm = render("tenant-a");
        assertThat(realm.get("realm").asString()).isEqualTo("rollingstone-tenant-a");
        assertSecuritySettings(realm);
    }

    static void assertSecuritySettings(JsonNode realm) {
        assertThat(realm.get("accessTokenLifespan").asInt()).isEqualTo(300);
        assertThat(realm.get("ssoSessionIdleTimeout").asInt()).isEqualTo(900);
        assertThat(realm.get("ssoSessionMaxLifespan").asInt()).isEqualTo(28800);
        assertThat(realm.get("revokeRefreshToken").asBoolean()).isTrue();
        assertThat(realm.get("refreshTokenMaxReuse").asInt()).isZero();
        assertThat(realm.get("registrationAllowed").asBoolean()).isFalse();
        assertThat(realm.get("bruteForceProtected").asBoolean()).isTrue();
        assertThat(realm.get("failureFactor").asInt()).isEqualTo(3);
        assertThat(realm.get("waitIncrementSeconds").asInt()).isEqualTo(900);
        assertThat(realm.get("passwordPolicy").asString()).contains("length(14)", "hashAlgorithm(pbkdf2-sha512)")
                .doesNotContainIgnoringCase("argon2");
        assertThat(realm.toString()).doesNotContain("RSA1_5", "rsa-enc-generated", "${");

        List<String> defaultRoleComposites = new ArrayList<>();
        realm.get("roles").get("realm").forEach(role -> {
            if (role.get("name").asString().startsWith("default-roles-")) {
                assertThat(role.path("composite").asBoolean()).isFalse();
            }
            if (role.has("composites")) {
                role.get("composites").get("realm").forEach(c -> defaultRoleComposites.add(c.asString()));
            }
        });
        assertThat(defaultRoleComposites).doesNotContain("offline_access");

        for (JsonNode client : realm.get("clients")) {
            assertThat(client.path("implicitFlowEnabled").asBoolean()).as(client.toString()).isFalse();
            assertThat(client.path("directAccessGrantsEnabled").asBoolean()).isFalse();
            if (client.path("publicClient").asBoolean()) {
                assertThat(client.get("attributes").get("pkce.code.challenge.method").asString()).isEqualTo("S256");
            }
            else {
                assertThat(client.get("clientAuthenticatorType").asString()).isEqualTo("client-jwt");
                assertThat(client.has("secret")).isFalse();
            }
        }
    }

    @Test
    void workloadClientsCarryOnlyAPublicKeyAndTheirActorType() throws Exception {
        JsonNode realm = render("tenant-b");
        JsonNode workload = null;
        for (JsonNode client : realm.get("clients")) {
            if (client.get("clientId").asString().equals("rollingstone-wave-planning-service-client")) {
                workload = client;
            }
        }
        assertThat(workload).isNotNull();
        JsonNode jwks = JSON.readTree(workload.get("attributes").get("jwks.string").asString());
        assertThat(jwks.get("keys").get(0).has("d")).isFalse();
        assertThat(jwks.get("keys").get(0).get("kty").asString()).isEqualTo("RSA");
        assertThat(workload.get("serviceAccountsEnabled").asBoolean()).isTrue();
        assertThat(workload.get("standardFlowEnabled").asBoolean()).isFalse();
        assertThat(workload.get("defaultClientScopes").toString()).contains("inventory.reserve", "rollingstone-tenant");
        assertThat(workload.get("protocolMappers").get(0).get("config").get("claim.value").asString()).isEqualTo("service");
    }

    @Test
    void rejectsInvalidInput() throws Exception {
        RSAPublicKey key = key(2048);
        assertThatThrownBy(() -> new WorkloadClient("inventory-client", key, "k", List.of("inventory.read"), "service"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadClient("rollingstone-x-client", key(1024), "k", List.of(), "service"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadClient("rollingstone-x-client", key, "k", List.of(), "human"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealmRenderer.render("{}", "Tenant_A", List.of(), List.of(), List.of(), Map.of(), List.of(),
                List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealmRenderer.render(template(), "platform", List.of(), List.of(), List.of(), JWKS_URLS,
                List.of(), List.of())).as("platform is reserved for rollingstone-platform (DEV-12 point 2)")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                Map.of("tenant", "http://localhost:8093/actuator/jwks"), List.of(), List.of()))
                .as("every service JWKS URL in the template is required").isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                Map.of("tenant", "javascript:alert(1)", "access", "http://localhost:8095/actuator/jwks"), List.of(),
                List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void serviceWorkloadClientsUseTheirServiceJwksUrlAndHoldNoKey() throws Exception {
        JsonNode realm = render("tenant-a");
        JsonNode tenant = client(realm, "rollingstone-tenant-service-client");
        assertThat(tenant.get("attributes").get("use.jwks.url").asString()).isEqualTo("true");
        assertThat(tenant.get("attributes").get("jwks.url").asString()).isEqualTo("http://localhost:8093/actuator/jwks");
        assertThat(tenant.get("attributes").has("jwks.string")).isFalse();
        assertThat(tenant.get("fullScopeAllowed").asBoolean()).isFalse();
        assertThat(tenant.get("defaultClientScopes").toString()).contains("access.bootstrap", "rollingstone-tenant");

        JsonNode access = client(realm, "rollingstone-access-service-client");
        assertThat(access.get("attributes").get("jwks.url").asString()).isEqualTo("http://localhost:8095/actuator/jwks");
        JsonNode serviceAccount = null;
        for (JsonNode user : realm.get("users")) {
            if ("rollingstone-access-service-client".equals(user.path("serviceAccountClientId").asString(null))) {
                serviceAccount = user;
            }
        }
        assertThat(serviceAccount).isNotNull();
        assertThat(serviceAccount.get("clientRoles").get("realm-management").toString())
                .isEqualTo("[\"view-users\",\"manage-users\"]");
        assertThat(realm.toString()).as("DEV-12 Prevent: nobody in a tenant realm is granted client management")
                .doesNotContain("manage-clients", "realm-admin", "manage-realm");
    }

    @Test
    void addsTheMasterDataRolesAndTheNewServiceAudiences() throws Exception {
        JsonNode realm = render("tenant-b");
        assertThat(realm.get("attributes").get("rollingstone.template.version").asString()).isEqualTo("3");
        assertThat(realm.get("roles").get("realm").toString()).contains("\"master-data-maintainer\"",
                "\"master-data-approver\"");
        String web = client(realm, "rollingstone-web").get("defaultClientScopes").toString();
        assertThat(web).contains("rollingstone-tenant-audience", "rollingstone-access-audience",
                "rollingstone-facility-audience", "rollingstone-masterdata-audience", "rollingstone-inventory-audience");
        for (String service : List.of("tenant", "access", "facility", "masterdata", "inventory")) {
            assertThat(client(realm, "rollingstone-" + service + "-service").get("bearerOnly").asBoolean()).isTrue();
        }
    }

    @Test
    void thePlatformRealmHasTheSameSecuritySettingsAndNoTenantClaim() throws Exception {
        RealmRenderer.Rendered rendered = RealmRenderer.renderPlatform(
                Files.readString(RepositoryRoot.resolve("infra/keycloak/platform-realm-template.json")),
                List.of("http://127.0.0.1:4299/callback"), RealmRenderer.PLATFORM_TEST_USERS);
        JsonNode realm = JSON.readTree(rendered.realmJson());
        assertThat(realm.get("realm").asString()).isEqualTo("rollingstone-platform");
        assertSecuritySettings(realm);
        assertThat(realm.toString()).as("DEV-12 point 2: platform tokens carry no tenant claim")
                .doesNotContain("\"tenant\"", "rollingstone-tenant\"", "${");
        assertThat(realm.get("defaultDefaultClientScopes").toString()).doesNotContain("rollingstone-tenant");
        assertThat(realm.get("browserFlow").asString()).isEqualTo("rollingstone-browser");
        JsonNode operator = realm.get("roles").get("realm").get(1);
        assertThat(operator.get("name").asString()).isEqualTo("platform-operator");
        assertThat(operator.get("composites").get("realm").toString()).contains("rollingstone-privileged");
        for (JsonNode client : realm.get("clients")) {
            assertThat(client.path("serviceAccountsEnabled").asBoolean()).as(client.get("clientId").asString()).isFalse();
        }
        JsonNode cli = client(realm, "rollingstone-platform-cli");
        assertThat(cli.get("redirectUris").toString()).isEqualTo("[\"http://127.0.0.1:4299/callback\"]");
        assertThat(rendered.userPasswords()).containsOnlyKeys("operator.platform");
    }

    static JsonNode client(JsonNode realm, String clientId) {
        for (JsonNode client : realm.get("clients")) {
            if (client.get("clientId").asString().equals(clientId)) {
                return client;
            }
        }
        throw new AssertionError("No client " + clientId);
    }

    @Test
    void testUserPasswordsAreGeneratedAndMeetThePolicy() throws Exception {
        RealmRenderer.Rendered first = RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                JWKS_URLS, List.of(), RealmRenderer.TEST_USERS);
        RealmRenderer.Rendered second = RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                JWKS_URLS, List.of(), RealmRenderer.TEST_USERS);
        assertThat(first.userPasswords()).hasSize(RealmRenderer.TEST_USERS.size());
        first.userPasswords().forEach((user, password) -> {
            assertThat(password.length()).isGreaterThanOrEqualTo(14);
            assertThat(second.userPasswords().get(user)).isNotEqualTo(password);
        });
    }

    @Test
    void renderingAgainKeepsThePasswordsOfUsersRenderedBefore() throws Exception {
        RealmRenderer.Rendered first = RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                JWKS_URLS, List.of(), RealmRenderer.TEST_USERS);
        java.util.Map<String, String> earlier = new java.util.LinkedHashMap<>(first.userPasswords());
        earlier.remove("approver.tenant-a");
        earlier.put("maintainer.tenant-a", "short\", \"injected");
        RealmRenderer.Rendered again = RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                JWKS_URLS, List.of(), RealmRenderer.TEST_USERS, earlier);
        assertThat(again.userPasswords().get("supervisor.tenant-a")).isEqualTo(first.userPasswords().get("supervisor.tenant-a"));
        assertThat(again.userPasswords().get("approver.tenant-a")).as("a new user gets a new password")
                .isNotEqualTo(first.userPasswords().get("approver.tenant-a")).matches(RealmRenderer.KEPT_PASSWORD);
        assertThat(again.userPasswords().get("maintainer.tenant-a")).as("only generated passwords are kept")
                .matches(RealmRenderer.KEPT_PASSWORD);
        assertThat(again.realmJson()).doesNotContain("injected");
        java.nio.file.Path file = java.nio.file.Files.createTempFile("users", ".env");
        java.nio.file.Files.writeString(file, "# comment\nsupervisor.tenant-a=test-abc\n");
        assertThat(RealmRenderer.readCredentials(file)).containsExactly(java.util.Map.entry("supervisor.tenant-a", "test-abc"));
        java.nio.file.Files.delete(file);
        assertThat(RealmRenderer.readCredentials(file)).isEmpty();
    }

    static JsonNode render(String tenant) throws Exception {
        List<WorkloadClient> clients = List.of(new WorkloadClient("rollingstone-wave-planning-service-client", key(3072),
                "wave-1", List.of("inventory.reserve"), "service"));
        RealmRenderer.Rendered rendered = RealmRenderer.render(template(), tenant, List.of("http://localhost:4200/callback"),
                List.of("http://localhost:4200"), List.of("http://localhost:4201/callback"), JWKS_URLS, clients,
                RealmRenderer.TEST_USERS);
        return JSON.readTree(rendered.realmJson());
    }

    static String template() throws Exception {
        return Files.readString(RepositoryRoot.resolve("infra/keycloak/realm-template.json"));
    }

    static RSAPublicKey key(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        return (RSAPublicKey) generator.generateKeyPair().getPublic();
    }
}

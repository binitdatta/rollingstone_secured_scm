package com.rollingstone.test.keycloak;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.keycloak.RealmRenderer;
import com.rollingstone.keycloak.RealmRenderer.WorkloadClient;
import com.rollingstone.test.containers.RepositoryRoot;

/** The realm template renders to valid JSON with the §3.2 settings (DEV-03, DEV-04, DEV-06, DEV-12; FEDRAMP §4, §7). */
class RealmRendererTest {

    static final JsonMapper JSON = new JsonMapper();

    @Test
    void rendersAValidRealmWithEverySecuritySetting() throws Exception {
        JsonNode realm = render("tenant-a");
        assertThat(realm.get("realm").asString()).isEqualTo("rollingstone-tenant-a");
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
        assertThatThrownBy(() -> RealmRenderer.render("{}", "Tenant_A", List.of(), List.of(), List.of(), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testUserPasswordsAreGeneratedAndMeetThePolicy() throws Exception {
        RealmRenderer.Rendered first = RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                List.of(), RealmRenderer.TEST_USERS);
        RealmRenderer.Rendered second = RealmRenderer.render(template(), "tenant-a", List.of(), List.of(), List.of(),
                List.of(), RealmRenderer.TEST_USERS);
        assertThat(first.userPasswords()).hasSize(RealmRenderer.TEST_USERS.size());
        first.userPasswords().forEach((user, password) -> {
            assertThat(password.length()).isGreaterThanOrEqualTo(14);
            assertThat(second.userPasswords().get(user)).isNotEqualTo(password);
        });
    }

    static JsonNode render(String tenant) throws Exception {
        List<WorkloadClient> clients = List.of(new WorkloadClient("rollingstone-wave-planning-service-client", key(3072),
                "wave-1", List.of("inventory.reserve"), "service"));
        RealmRenderer.Rendered rendered = RealmRenderer.render(template(), tenant, List.of("http://localhost:4200/callback"),
                List.of("http://localhost:4200"), List.of("http://localhost:4201/callback"), clients, RealmRenderer.TEST_USERS);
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

package com.rollingstone.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.tokens.KeycloakTokens;

/**
 * The access API against real tenant realms: the role catalog, role grants, scopes with If-Match, disabling a user
 * (which ends their sessions), separation of duties, and what the access client itself may not do in Keycloak.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2, §6 AC3, AC6, AC7, AC12; ADR-0006 §3, §5; WMS §15, §19.
 */
class AccessApiIT extends AccessITBase {

    @Test
    void theRoleCatalogIsTheRealmsRolesWithPrivilegedOnesMarked() {
        JsonNode roles = json(get("/v1/access/roles", administrator("tenant-a")));
        Map<String, Boolean> privileged = new java.util.HashMap<>();
        roles.forEach(role -> privileged.put(role.get("name").asString(), role.get("privileged").asBoolean()));
        assertThat(privileged).containsEntry("picker", false).containsEntry("wave-planner", false)
                .containsEntry("tenant-administrator", true).containsEntry("rollingstone-privileged", true);
        assertThat(privileged.keySet()).doesNotContain("offline_access", "uma_authorization",
                "default-roles-rollingstone-tenant-a");
    }

    @Test
    void usersAreListedWithoutPersonalDataOrServiceAccounts() {
        Person person = newPerson("tenant-a");
        JsonNode users = json(get("/v1/access/users?search=" + person.username(), administrator("tenant-a")));
        assertThat(users).hasSize(1);
        assertThat(users.get(0).get("id").asString()).isEqualTo(person.id());
        assertThat(users.get(0).propertyNames()).containsExactlyInAnyOrder("id", "username", "enabled");
        JsonNode all = json(get("/v1/access/users?max=100", administrator("tenant-a")));
        all.forEach(user -> assertThat(user.get("username").asString()).doesNotStartWith("service-account-"));
    }

    @Test
    void aRoleIsGrantedAndRevokedInTheRealmAndAudited() {
        Person person = newPerson("tenant-a");
        String token = administrator("tenant-a");
        assertThat(put("/v1/access/users/" + person.id() + "/roles/picker", token, null).statusCode()).isEqualTo(204);
        assertThat(roles("tenant-a", person.id())).contains("picker");
        JsonNode user = json(get("/v1/access/users/" + person.id(), token));
        assertThat(user.get("roles").valueStream().map(JsonNode::asString)).contains("picker");

        assertThat(delete("/v1/access/users/" + person.id() + "/roles/picker", token).statusCode()).isEqualTo(204);
        assertThat(roles("tenant-a", person.id())).doesNotContain("picker");
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a'"
                + " AND payload->>'$.action' IN ('access.role.grant', 'access.role.revoke')"
                + " AND payload->>'$.outcome' = 'SUCCESS' AND payload->>'$.resource' LIKE ?", "%" + person.id() + "%"))
                .isEqualTo(2);
    }

    @Test
    void privilegedAndUnknownRolesAreNotGrantedHere() {
        Person person = newPerson("tenant-a");
        String token = administrator("tenant-a");
        assertThat(put("/v1/access/users/" + person.id() + "/roles/tenant-administrator", token, null).statusCode())
                .isEqualTo(403);
        assertThat(put("/v1/access/users/" + person.id() + "/roles/rollingstone-privileged", token, null).statusCode())
                .isEqualTo(403);
        assertThat(put("/v1/access/users/" + person.id() + "/roles/no-such-role", token, null).statusCode())
                .isEqualTo(404);
        assertThat(put("/v1/access/users/" + person.id() + "/roles/realm-admin", token, null).statusCode())
                .isEqualTo(404);
        assertThat(roles("tenant-a", person.id())).doesNotContain("tenant-administrator", "rollingstone-privileged");
    }

    @Test
    void scopesNeedIfMatchAndPublishUserScopeChanged() {
        Person person = newPerson("tenant-a", "inbound-supervisor");
        String token = administrator("tenant-a");
        String path = "/v1/access/users/" + person.id() + "/scopes";
        HttpResponse<String> read = get("/v1/access/users/" + person.id(), token);
        assertThat(read.headers().firstValue("ETag")).contains("\"v0\"");
        Map<String, Object> wh1 = scopes(Map.of("facility", "WH1"), Map.of("facility", "WH2", "zone", "Z1"));

        assertThat(put(path, token, wh1).statusCode()).isEqualTo(428);
        HttpResponse<String> set = put(path, token, wh1, "If-Match", "\"v0\"");
        assertThat(set.statusCode()).as(set.body()).isEqualTo(200);
        assertThat(set.headers().firstValue("ETag")).contains("\"v1\"");
        assertThat(json(set).get("scopes")).hasSize(2);
        assertThat(put(path, token, scopes(Map.of("facility", "ALL")), "If-Match", "\"v0\"").statusCode())
                .isEqualTo(412);

        JsonNode user = json(get("/v1/access/users/" + person.id(), token));
        assertThat(user.at("/access/version").asLong()).isEqualTo(1);
        assertThat(user.at("/access/scopes/0/facility").asString()).isEqualTo("WH1");
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'UserScopeChanged'"
                + " AND aggregate_id = ?", person.id())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM user_access_history WHERE tenant_id = 'tenant-a' AND subject = ?",
                person.id())).isEqualTo(1);
        JsonNode history = json(get("/v1/access/users/" + person.id() + "/history", token));
        assertThat(history.get(0).get("change").asString()).isEqualTo("SCOPES");
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a'"
                + " AND payload->>'$.action' = 'access.scopes.set' AND payload->>'$.outcome' = 'SUCCESS'"
                + " AND payload->>'$.resource' LIKE ?", "%" + person.id() + "%")).isEqualTo(1);
    }

    @Test
    void malformedScopesAreRejected() {
        Person person = newPerson("tenant-a");
        String path = "/v1/access/users/" + person.id() + "/scopes";
        String token = administrator("tenant-a");
        assertThat(put(path, token, scopes(Map.of("facility", "WH 1; DROP")), "If-Match", "\"v0\"").statusCode())
                .isEqualTo(400);
        assertThat(put(path, token, scopes(Map.of("zone", "Z1")), "If-Match", "\"v0\"").statusCode()).isEqualTo(400);
        assertThat(put(path, token, Map.of(), "If-Match", "\"v0\"").statusCode()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) FROM user_access WHERE tenant_id = 'tenant-a' AND subject = ?", person.id()))
                .isZero();
    }

    @Test
    void nobodyChangesTheirOwnAccess() {
        Person self = newPerson("tenant-a", "picker");
        String token = REALMS.human("tenant-a", self.id(), AUDIENCE, ADMIN_ROLE);
        assertThat(put("/v1/access/users/" + self.id() + "/roles/wave-planner", token, null).statusCode()).isEqualTo(403);
        assertThat(delete("/v1/access/users/" + self.id() + "/roles/picker", token).statusCode()).isEqualTo(403);
        assertThat(put("/v1/access/users/" + self.id() + "/scopes", token, scopes(Map.of("facility", "ALL")),
                "If-Match", "\"v0\"").statusCode()).isEqualTo(403);
        assertThat(post("/v1/access/users/" + self.id() + "/disable", token, "If-Match", "\"v0\"").statusCode())
                .isEqualTo(403);
        assertThat(roles("tenant-a", self.id())).contains("picker").doesNotContain("wave-planner");
        assertThat(count("SELECT COUNT(*) FROM user_access WHERE tenant_id = 'tenant-a' AND subject = ?", self.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a' AND payload->>'$.subject' = ?"
                + " AND payload->>'$.authorizationDecision' = 'DENY'", self.id())).isGreaterThanOrEqualTo(4);
    }

    @Test
    void disablingAUserEndsTheirSessionsAndPublishesUserDisabled() {
        Person person = newPerson("tenant-a", "picker");
        KeycloakTokens.TokenResponse session = signIn("tenant-a", person);
        String refreshToken = session.field("refresh_token");
        assertThat(refreshToken).isNotBlank();
        String token = administrator("tenant-a");
        String path = "/v1/access/users/" + person.id() + "/disable";

        assertThat(post(path, token).statusCode()).isEqualTo(428);
        Instant started = Instant.now();
        HttpResponse<String> disabled = post(path, token, "If-Match", "\"v0\"");
        assertThat(disabled.statusCode()).as(disabled.body()).isEqualTo(200);
        assertThat(json(disabled).get("status").asString()).isEqualTo("DISABLED");
        System.out.println("Access: disable to ended sessions " + Duration.between(started, Instant.now()).toMillis() + " ms");

        assertThat(keycloakUser("tenant-a", person.id()).get("enabled").asBoolean()).isFalse();
        assertThat(admin.json(admin.send("GET", "/admin/realms/rollingstone-tenant-a/users/" + person.id() + "/sessions",
                null))).isEmpty();
        assertThat(KeycloakTokens.refresh("tenant-a", "rollingstone-web", refreshToken, null).status()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'UserDisabled'"
                + " AND aggregate_id = ?", person.id())).isEqualTo(1);

        // Repeating it changes nothing; the user's scopes can no longer be changed.
        assertThat(post(path, token, "If-Match", "\"v1\"").statusCode()).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'UserDisabled'"
                + " AND aggregate_id = ?", person.id())).isEqualTo(1);
        assertThat(put("/v1/access/users/" + person.id() + "/scopes", token, scopes(Map.of("facility", "WH1")),
                "If-Match", "\"v1\"").statusCode()).isEqualTo(409);
    }

    @Test
    void aDisabledAdministratorIsRefusedAtOnce() {
        Person other = newPerson("tenant-a", ADMIN_ROLE);
        String othersToken = REALMS.human("tenant-a", other.id(), AUDIENCE, ADMIN_ROLE);
        assertThat(get("/v1/access/roles", othersToken).statusCode()).isEqualTo(200);
        assertThat(post("/v1/access/users/" + other.id() + "/disable", administrator("tenant-a"), "If-Match", "\"v0\"")
                .statusCode()).isEqualTo(200);
        assertThat(get("/v1/access/roles", othersToken).statusCode()).isEqualTo(401);
    }

    @Test
    void onlyTenantAdministratorsOfATrustedRealmGetIn() {
        assertThat(get("/v1/access/roles", null).statusCode()).isEqualTo(401);
        assertThat(get("/v1/access/roles", REALMS.human("tenant-a", UUID.randomUUID().toString(), AUDIENCE, "picker"))
                .statusCode()).isEqualTo(403);
        // AC3: a platform token has no tenant and its issuer is not a tenant realm.
        String platform = REALMS.token("platform", AUDIENCE, claims -> claims.claim("tenant", null)
                .claim("actor_type", "human").claim("realm_access", Map.of("roles", List.of(ADMIN_ROLE))));
        assertThat(get("/v1/access/roles", platform).statusCode()).isEqualTo(401);
        // A workload token, even with the role, is not a person administering people.
        String workload = REALMS.token("tenant-a", AUDIENCE, claims -> claims.claim("realm_access",
                Map.of("roles", List.of(ADMIN_ROLE))));
        assertThat(get("/v1/access/roles", workload).statusCode()).isEqualTo(403);
        // Another service's audience.
        assertThat(get("/v1/access/roles", REALMS.human("tenant-a", UUID.randomUUID().toString(),
                "rollingstone-inventory-service", ADMIN_ROLE)).statusCode()).isEqualTo(401);
    }

    /** AC7: the access client manages users in its own realm only; it cannot touch clients, realm settings or another realm. */
    @Test
    void theAccessClientCannotManageClientsRealmsOrAnotherTenant() throws Exception {
        String token = KeycloakTokens.clientCredentials("tenant-a", "rollingstone-access-service-client").accessToken();
        assertThat(token).isNotBlank();
        String base = RollingstoneKeycloak.baseUrl() + "/admin/realms/";
        assertThat(call("GET", base + "rollingstone-tenant-a/users?max=1", token, null)).isEqualTo(200);
        assertThat(call("POST", base + "rollingstone-tenant-a/clients", token,
                "{\"clientId\": \"rollingstone-rogue-client\"}")).isEqualTo(403);
        assertThat(call("GET", base + "rollingstone-tenant-a/clients", token, null)).isEqualTo(403);
        assertThat(call("PUT", base + "rollingstone-tenant-a", token, "{\"registrationAllowed\": true}")).isEqualTo(403);
        assertThat(call("GET", base + "rollingstone-tenant-b/users?max=1", token, null)).isIn(401, 403);
        assertThat(call("GET", base + "master/users?max=1", token, null)).isIn(401, 403);
    }

    private int call(String method, String url, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).header("Authorization", "Bearer " + token)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private List<String> roles(String tenantKey, String userId) {
        return admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenantKey + "/users/" + userId
                + "/role-mappings/realm", null)).valueStream().map(role -> role.get("name").asString()).toList();
    }
}

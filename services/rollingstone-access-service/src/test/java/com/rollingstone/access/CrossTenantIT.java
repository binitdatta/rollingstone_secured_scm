package com.rollingstone.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

import tools.jackson.databind.JsonNode;

import com.rollingstone.access.persistence.AccessStore;
import com.rollingstone.policy.ScopeGrant;
import com.rollingstone.policy.UserScopes;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;

/**
 * DEV-02 control 5 for the access service: a tenant-b administrator cannot see or change a tenant-a user through any
 * endpoint (404, indistinguishable from a missing user; ADR-0002), and the store never returns or changes another
 * tenant's rows. The coverage gate fails if an endpoint or SQL method has no test here.
 *
 * <p>Implements: DEV-02 control 5; DEV-03; ADR-0002; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC4.
 */
class CrossTenantIT extends AccessITBase {

    static final TenantKey A = TenantKey.of("tenant-a");
    static final TenantKey B = TenantKey.of("tenant-b");

    @Autowired
    ApplicationContext context;

    @Autowired
    AccessStore store;

    @Test
    @CrossTenantTest(endpoints = { "GET /v1/access/users/{userId}", "GET /v1/access/users/{userId}/history" })
    void anotherTenantsUserIsNotFound() {
        Person person = newPerson("tenant-a");
        String b = administrator("tenant-b");
        assertThat(get("/v1/access/users/" + person.id(), b).statusCode()).isEqualTo(404);
        assertThat(get("/v1/access/users/" + person.id() + "/history", b).statusCode()).isEqualTo(404);
        assertThat(get("/v1/access/users/" + person.id(), administrator("tenant-a")).statusCode()).isEqualTo(200);
    }

    @Test
    @CrossTenantTest(endpoints = "GET /v1/access/users")
    void theUserListHoldsOnlyTheCallersRealm() {
        Person person = newPerson("tenant-a");
        JsonNode users = json(get("/v1/access/users?search=" + person.username(), administrator("tenant-b")));
        assertThat(users).isEmpty();
        // X-Tenant-ID is never a source of tenant context (FEDRAMP §8).
        JsonNode spoofed = json(send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                "http://localhost:" + port + "/v1/access/users?search=" + person.username()))
                .header("Authorization", "Bearer " + administrator("tenant-b")).header("X-Tenant-ID", "tenant-a")
                .GET().build()));
        assertThat(spoofed).isEmpty();
    }

    @Test
    @CrossTenantTest(endpoints = "GET /v1/access/roles")
    void theRoleCatalogIsTheCallersRealms() {
        String role = "rollingstone-crosstenant-" + UUID.randomUUID().toString().substring(0, 8);
        admin.require(admin.send("POST", "/admin/realms/rollingstone-tenant-a/roles",
                "{\"name\": \"" + role + "\"}"), 201);
        JsonNode roles = json(get("/v1/access/roles", administrator("tenant-b")));
        assertThat(roles.valueStream().map(r -> r.get("name").asString())).isNotEmpty().doesNotContain(role);
        assertThat(json(get("/v1/access/roles", administrator("tenant-a"))).valueStream()
                .map(r -> r.get("name").asString())).contains(role);
    }

    @Test
    @CrossTenantTest(endpoints = { "PUT /v1/access/users/{userId}/roles/{role}",
            "DELETE /v1/access/users/{userId}/roles/{role}" })
    void anotherTenantsRolesCannotBeChanged() {
        Person person = newPerson("tenant-a", "picker");
        String b = administrator("tenant-b");
        assertThat(put("/v1/access/users/" + person.id() + "/roles/wave-planner", b, null).statusCode()).isEqualTo(404);
        assertThat(delete("/v1/access/users/" + person.id() + "/roles/picker", b).statusCode()).isEqualTo(404);
        List<String> roles = admin.json(admin.send("GET", "/admin/realms/rollingstone-tenant-a/users/" + person.id()
                + "/role-mappings/realm", null)).valueStream().map(r -> r.get("name").asString()).toList();
        assertThat(roles).contains("picker").doesNotContain("wave-planner");
    }

    @Test
    @CrossTenantTest(endpoints = { "PUT /v1/access/users/{userId}/scopes", "POST /v1/access/users/{userId}/disable" })
    void anotherTenantsScopesAndStatusCannotBeChanged() {
        Person person = newPerson("tenant-a");
        String b = administrator("tenant-b");
        assertThat(put("/v1/access/users/" + person.id() + "/scopes", b, scopes(Map.of("facility", "ALL")),
                "If-Match", "\"v0\"").statusCode()).isEqualTo(404);
        assertThat(post("/v1/access/users/" + person.id() + "/disable", b, "If-Match", "\"v0\"").statusCode())
                .isEqualTo(404);
        assertThat(keycloakUser("tenant-a", person.id()).get("enabled").asBoolean()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM user_access WHERE subject = ?", person.id())).isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE aggregate_id = ?", person.id())).isZero();
    }

    @Test
    @CrossTenantTest(endpoints = "POST /v1/access/bootstrap/administrator-scope")
    void anotherTenantsAdministratorCannotBeBootstrapped() {
        Person administrator = newPerson("tenant-a", ADMIN_ROLE);
        String tenantB = REALMS.token("tenant-b", AUDIENCE, claims -> claims.claim("azp", "rollingstone-tenant-service-client")
                .claim("scope", "access.bootstrap"));
        assertThat(send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                "http://localhost:" + port + "/v1/access/bootstrap/administrator-scope"))
                .header("Authorization", "Bearer " + tenantB).header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"userId\": \"" + administrator.id() + "\"}"))
                .build()).statusCode()).isEqualTo(404);
        assertThat(count("SELECT COUNT(*) FROM user_access WHERE subject = ?", administrator.id())).isZero();
    }

    @Test
    @CrossTenantTest(sqlAccess = { "AccessStore#find", "AccessStore#record", "AccessStore#write",
            "AccessStore#history" })
    void theStoreKeepsTenantsApart() {
        String subject = UUID.randomUUID().toString();
        assertThat(store.write(A, subject, 0, UserScopes.Status.ACTIVE, List.of(new ScopeGrant("WH1", null, null)),
                AccessStore.Change.SCOPES, "test", Instant.now())).isPresent();

        assertThat(store.record(B, subject)).isEmpty();
        assertThat(store.find(B, subject).version()).isZero();
        assertThat(store.find(B, subject).grants()).isEmpty();
        assertThat(store.history(B, subject)).isEmpty();
        // Tenant-a's version 1 does not exist in tenant-b, so the conditional update changes nothing.
        assertThat(store.write(B, subject, 1, UserScopes.Status.DISABLED, List.of(), AccessStore.Change.DISABLED,
                "test", Instant.now())).isEmpty();

        assertThat(store.find(A, subject).version()).isEqualTo(1);
        assertThat(store.find(A, subject).grants()).containsExactly(new ScopeGrant("WH1", null, null));
        assertThat(store.history(A, subject)).hasSize(1);
    }

    @Test
    void everyEndpointAndSqlMethodHasACrossTenantTest() {
        CrossTenantCoverage.Report report = CrossTenantCoverage.analyze(context, "com.rollingstone.access",
                "com.rollingstone.access");
        assertThat(report.required()).contains("PUT /v1/access/users/{userId}/scopes", "sql AccessStore#write");
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.access", "com.rollingstone.access");
    }
}

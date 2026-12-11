package com.rollingstone.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Provisioning gives a tenant's first administrator scope ALL, once, through the tenant service's workload client
 * (ADR-0006 §4: roles never imply scope, and nobody sets their own). Nothing else may call it, and it never
 * overwrites a scope record that already exists.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 step 6, §3.2; ADR-0006 §4; DEV-12.
 */
class BootstrapIT extends AccessITBase {

    static final String PATH = "/v1/access/bootstrap/administrator-scope";
    static final String TENANT_SERVICE_CLIENT = "rollingstone-tenant-service-client";

    static String workload(String tenantKey, String clientId, String scope) {
        return REALMS.token(tenantKey, AUDIENCE, claims -> claims.claim("azp", clientId).claim("scope", scope));
    }

    HttpResponse<String> bootstrap(String token, String userId) {
        return send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + PATH))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("userId", userId)))).build());
    }

    @Test
    void theFirstAdministratorGetsAllOnceAndAuditedAsTheTenantService() {
        Person administrator = newPerson("tenant-a", ADMIN_ROLE);
        String token = workload("tenant-a", TENANT_SERVICE_CLIENT, "access.bootstrap");

        HttpResponse<String> first = bootstrap(token, administrator.id());
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(json(first).get("result").asString()).isEqualTo("GRANTED");
        assertThat(count("SELECT COUNT(*) FROM user_scope WHERE tenant_id = 'tenant-a' AND subject = ?"
                + " AND facility = 'ALL' AND zone IS NULL AND owner IS NULL", administrator.id())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'UserScopeChanged'"
                + " AND aggregate_id = ?", administrator.id())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id = 'tenant-a'"
                + " AND payload->>'$.action' = 'access.scopes.bootstrap' AND payload->>'$.outcome' = 'SUCCESS'"
                + " AND payload->>'$.client' = ? AND payload->>'$.actorType' = 'SERVICE'", TENANT_SERVICE_CLIENT))
                .isGreaterThanOrEqualTo(1);

        HttpResponse<String> again = bootstrap(token, administrator.id());
        assertThat(json(again).get("result").asString()).isEqualTo("UNCHANGED");
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_type = 'UserScopeChanged'"
                + " AND aggregate_id = ?", administrator.id())).isEqualTo(1);
    }

    @Test
    void scopesSetSinceAreNeverOverwritten() {
        Person administrator = newPerson("tenant-a", ADMIN_ROLE);
        assertThat(put("/v1/access/users/" + administrator.id() + "/scopes", administrator("tenant-a"),
                scopes(Map.of("facility", "WH1")), "If-Match", "\"v0\"").statusCode()).isEqualTo(200);
        HttpResponse<String> response = bootstrap(workload("tenant-a", TENANT_SERVICE_CLIENT, "access.bootstrap"),
                administrator.id());
        assertThat(json(response).get("result").asString()).isEqualTo("UNCHANGED");
        assertThat(count("SELECT COUNT(*) FROM user_scope WHERE tenant_id = 'tenant-a' AND subject = ? AND facility = 'ALL'",
                administrator.id())).isZero();
    }

    @Test
    void onlyAnAdministratorCanBeGivenAll() {
        Person picker = newPerson("tenant-a", "picker");
        assertThat(bootstrap(workload("tenant-a", TENANT_SERVICE_CLIENT, "access.bootstrap"), picker.id()).statusCode())
                .isEqualTo(404);
        assertThat(count("SELECT COUNT(*) FROM user_access WHERE tenant_id = 'tenant-a' AND subject = ?", picker.id()))
                .isZero();
    }

    @Test
    void nobodyButTheTenantServiceClientWithTheScopeMayCallIt() {
        Person administrator = newPerson("tenant-a", ADMIN_ROLE);
        assertThat(bootstrap(workload("tenant-a", "rollingstone-inventory-service-client", "access.bootstrap"),
                administrator.id()).statusCode()).as("another workload").isEqualTo(403);
        assertThat(bootstrap(workload("tenant-a", TENANT_SERVICE_CLIENT, "inventory.read"), administrator.id())
                .statusCode()).as("no access.bootstrap").isEqualTo(403);
        String person = REALMS.token("tenant-a", AUDIENCE, claims -> claims.subject(administrator.id())
                .claim("azp", TENANT_SERVICE_CLIENT).claim("actor_type", "human").claim("scope", "access.bootstrap")
                .claim("realm_access", Map.of("roles", java.util.List.of(ADMIN_ROLE))));
        assertThat(bootstrap(person, administrator.id()).statusCode()).as("a person, even with the scope").isEqualTo(403);
        assertThat(bootstrap(administrator("tenant-a"), administrator.id()).statusCode()).as("a tenant administrator")
                .isEqualTo(403);
        assertThat(count("SELECT COUNT(*) FROM user_access WHERE tenant_id = 'tenant-a' AND subject = ?",
                administrator.id())).isZero();
    }
}

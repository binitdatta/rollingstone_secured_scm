package com.rollingstone.tenantservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import tools.jackson.databind.JsonNode;

import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.tokens.KeycloakTokens;
import com.rollingstone.tenantservice.keycloak.KeycloakException;
import com.rollingstone.tenantservice.keycloak.RealmTemplate;

/**
 * Provisioning as a persisted step machine (decision D4), against real Keycloak, MySQL and RabbitMQ (Phase 3a AC1, AC2):
 * <ul>
 * <li>one request creates a working realm from the template, its first administrator, and the trust of every service;</li>
 * <li>repeating it changes nothing; a different request for the same key is refused;</li>
 * <li>a failure before activation leaves no realm behind, and the next request starts a new attempt;</li>
 * <li>a realm this provisioning did not create is never touched;</li>
 * <li>a failure after activation leaves the tenant active, and repeating the request resumes it;</li>
 * <li>the temporary password reaches only the operator: not the database, the audit trail or the logs.</li>
 * </ul>
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1, §6 AC1, AC2, AC12; WMS §14 "Provisioning"; DEV-03, DEV-12;
 * FEDRAMP §4 "Administration", §10.
 */
class ProvisioningIT extends TenantServiceITBase {

    @Autowired
    TrustedIssuerRegistry registry;

    @Test
    void oneRequestProvisionsAWorkingRealmItsAdministratorAndTrust() {
        String tenant = newTenantKey();
        JsonNode body = provisioned(tenant);

        assertThat(body.path("outcome").asString()).isEqualTo("COMPLETED");
        JsonNode view = body.path("tenant");
        assertThat(view.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(view.path("tier").asString()).isEqualTo("STANDARD");
        assertThat(view.path("cell").asString()).isEqualTo("local-1");
        assertThat(view.path("issuer").asString()).isEqualTo(RollingstoneKeycloak.issuer(tenant));
        assertThat(view.path("provisioning").path("steps").valueStream().map(step -> step.path("step").asString() + ":"
                + step.path("status").asString())).containsExactly("RESERVE_KEY:DONE", "CREATE_REALM:DONE",
                "VERIFY_REALM:DONE", "CREATE_ADMINISTRATOR:DONE", "ACTIVATE:DONE", "WORKLOAD_ACCESS:DONE",
                "ADMINISTRATOR_SCOPE:DONE", "RESTRICT_DEFAULT_ROLE:DONE");

        // The first administrator got scope ALL from the access service, asked with this service's workload token
        // in the new realm, carrying access.bootstrap and the access service's audience (ADR-0006 §4; DEV-12).
        List<StubAccessService.Call> calls = ACCESS.callsFor(administratorId(tenant));
        assertThat(calls).hasSize(1);
        JsonNode claims = calls.get(0).claims();
        assertThat(claims.path("iss").asString()).isEqualTo(RollingstoneKeycloak.issuer(tenant));
        assertThat(claims.path("tenant").asString()).isEqualTo(tenant);
        assertThat(claims.path("azp").asString()).isEqualTo("rollingstone-tenant-service-client");
        assertThat(claims.path("actor_type").asString()).isEqualTo("service");
        assertThat(claims.path("scope").asString().split(" ")).contains("access.bootstrap");
        assertThat(claims.path("aud").toString()).contains("rollingstone-access-service");

        // The realm exists, rendered from the template, marked with the attempt that created it.
        JsonNode realm = admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenant, null));
        assertThat(realm.path("attributes").path(RealmTemplate.PROVISIONING_RUN).asString())
                .isEqualTo(view.path("provisioning").path("runId").asString());
        assertThat(realm.path("attributes").path(RealmTemplate.TEMPLATE_VERSION).asString()).isEqualTo("3");
        // Its default role grants nothing: no offline_access, so no offline tokens (DEV-05).
        assertThat(admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenant
                + "/roles/default-roles-rollingstone-" + tenant + "/composites", null))).isEmpty();

        // The first administrator: tenant administrator, temporary password, passkey and new password required.
        JsonNode administrator = body.path("administrator");
        assertThat(administrator.path("username").asString()).isEqualTo("administrator");
        String password = administrator.path("temporaryPassword").asString();
        assertThat(password).hasSize(24);
        JsonNode user = admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenant
                + "/users?exact=true&username=administrator", null)).get(0);
        assertThat(user.path("requiredActions").valueStream().map(JsonNode::asString))
                .contains("UPDATE_PASSWORD", "webauthn-register");
        assertThat(admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenant + "/users/"
                + user.path("id").asString() + "/role-mappings/realm", null)).valueStream()
                .map(role -> role.path("name").asString())).contains("tenant-administrator");
        // The temporary password works, and leads to the required actions rather than to a session.
        KeycloakTokens.LoginResult login = KeycloakTokens.login(KeycloakTokens.browser(), tenant, "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", KeycloakTokens.Pkce.create(), "administrator", password);
        assertThat(login.code()).isEmpty();
        assertThat(login.page().toLowerCase()).containsAnyOf("update password", "new password", "password-new");

        // This service trusts the new issuer (its own allowlist, read from the tenant stream).
        assertThat(registry.findByIssuer(RollingstoneKeycloak.issuer(tenant))).isPresent();

        // The password went to the operator only.
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE ?", "%" + password + "%")).isZero();
        assertThat(count("SELECT COUNT(*) FROM provisioning_step WHERE detail LIKE ?", "%" + password + "%")).isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE envelope LIKE ?", "%" + password + "%")).isZero();
        // Every step is audited, with the operator as subject and no tenant (DEV-12 point 2).
        assertThat(count("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id IS NULL AND payload->>'$.resource' = ?",
                "tenant/" + tenant)).isGreaterThanOrEqualTo(8);
    }

    @Test
    void repeatingTheRequestChangesNothingAndADifferentOneIsRefused() {
        String tenant = newTenantKey();
        JsonNode first = provisioned(tenant);

        HttpResponse<String> again = provision(tenant);
        assertThat(again.statusCode()).isEqualTo(200);
        JsonNode repeated = json(again);
        assertThat(repeated.path("outcome").asString()).isEqualTo("ALREADY_PROVISIONED");
        assertThat(repeated.has("administrator") && !repeated.path("administrator").isNull()).isFalse();
        assertThat(repeated.path("tenant").path("version").asLong()).isEqualTo(first.path("tenant").path("version").asLong());
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = ?", tenant)).isEqualTo(1);

        HttpResponse<String> different = post("/v1/platform/tenants", operatorToken(),
                java.util.Map.of("tenantKey", tenant, "displayName", "Another name"), "Idempotency-Key", "test-" + UUID.randomUUID());
        assertThat(different.statusCode()).isEqualTo(409);
    }

    @Test
    void aFailureBeforeActivationLeavesNoRealmAndTheNextRequestStartsAgain() {
        String tenant = newTenantKey();
        doThrow(new KeycloakException("Grant role", 500)).when(keycloak).grantRealmRole(anyString(), anyString(),
                eq("tenant-administrator"));

        HttpResponse<String> failed = provision(tenant);
        assertThat(failed.statusCode()).isEqualTo(502);
        JsonNode problem = json(failed);
        assertThat(problem.path("failedStep").asString()).isEqualTo("CREATE_ADMINISTRATOR");
        assertThat(problem.path("detail").asString()).contains("was removed").doesNotContain("Exception");
        assertThat(realmStatus(tenant)).as("no realm left behind").isEqualTo(404);
        assertThat(registry.findByIssuer(RollingstoneKeycloak.issuer(tenant))).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM outbox WHERE tenant_id = ?", tenant)).isZero();
        JsonNode status = json(get("/v1/platform/tenants/" + tenant, operatorToken()));
        assertThat(status.path("status").asString()).isEqualTo("FAILED");
        assertThat(status.path("provisioning").path("realmRemoved").asBoolean()).isTrue();

        org.mockito.Mockito.reset(keycloak);
        JsonNode retried = provisioned(tenant);
        assertThat(retried.path("tenant").path("provisioning").path("attempt").asInt()).isEqualTo(2);
        assertThat(realmStatus(tenant)).isEqualTo(200);
    }

    @Test
    void aRealmThisProvisioningDidNotCreateIsNeverTouched() {
        String tenant = newTenantKey();
        admin.require(admin.send("POST", "/admin/realms", "{\"realm\": \"rollingstone-" + tenant + "\", \"enabled\": false}"),
                201);

        HttpResponse<String> refused = provision(tenant);
        assertThat(refused.statusCode()).isEqualTo(502);
        assertThat(json(refused).path("failedStep").asString()).isEqualTo("RESERVE_KEY");
        assertThat(json(refused).path("detail").asString()).contains("No realm had been created");
        assertThat(realmStatus(tenant)).as("the foreign realm is still there").isEqualTo(200);
        admin.send("DELETE", "/admin/realms/rollingstone-" + tenant, null);
    }

    @Test
    void aTenantProvisionedBeforeTheAdministratorScopeStepGetsItWhenTheRequestIsRepeated() {
        String tenant = newTenantKey();
        provisioned(tenant);
        String realm = "/admin/realms/rollingstone-" + tenant;
        // As a template version 2 realm: no access.bootstrap scope, and a run completed without the step.
        String client = admin.json(admin.send("GET", realm + "/clients?clientId=rollingstone-tenant-service-client", null))
                .get(0).get("id").asString();
        String scope = admin.json(admin.send("GET", realm + "/client-scopes", null)).valueStream()
                .filter(s -> s.get("name").asString().equals("access.bootstrap")).findFirst().orElseThrow()
                .get("id").asString();
        admin.require(admin.send("DELETE", realm + "/clients/" + client + "/default-client-scopes/" + scope, null), 204);
        admin.require(admin.send("DELETE", realm + "/client-scopes/" + scope, null), 204);
        jdbc.sql("DELETE FROM provisioning_step WHERE tenant_id = ? AND step = 'ADMINISTRATOR_SCOPE'").param(1, tenant)
                .update();
        // ... and, as realms provisioned before RESTRICT_DEFAULT_ROLE, a default role that grants offline_access.
        String defaultRole = realm + "/roles/default-roles-rollingstone-" + tenant;
        admin.require(admin.send("POST", defaultRole + "/composites", "[" + admin.send("GET", realm
                + "/roles/offline_access", null).body() + "]"), 204);
        assertThat(admin.json(admin.send("GET", defaultRole + "/composites", null))).isNotEmpty();
        jdbc.sql("DELETE FROM provisioning_step WHERE tenant_id = ? AND step = 'RESTRICT_DEFAULT_ROLE'").param(1, tenant)
                .update();

        HttpResponse<String> repeated = provision(tenant);
        assertThat(repeated.statusCode()).as(repeated.body()).isEqualTo(200);
        JsonNode body = json(repeated);
        assertThat(body.path("outcome").asString()).isEqualTo("UPDATED");
        assertThat(body.path("administrator").isMissingNode() || body.path("administrator").isNull()).isTrue();
        JsonNode run = body.path("tenant").path("provisioning");
        assertThat(run.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(run.path("attempt").asInt()).isEqualTo(1);
        assertThat(run.path("steps").valueStream().filter(step -> step.path("step").asString()
                .equals("ADMINISTRATOR_SCOPE")).findFirst().orElseThrow().path("detail").asString())
                .contains("client scope access.bootstrap added from template version 3", "UNCHANGED");
        assertThat(admin.json(admin.send("GET", realm + "/clients/" + client + "/default-client-scopes", null))
                .valueStream().map(s -> s.get("name").asString())).contains("access.bootstrap");
        assertThat(ACCESS.callsFor(administratorId(tenant))).hasSize(2);
        assertThat(run.path("steps").valueStream().filter(step -> step.path("step").asString()
                .equals("RESTRICT_DEFAULT_ROLE")).findFirst().orElseThrow().path("detail").asString())
                .contains("removed offline_access");
        assertThat(admin.json(admin.send("GET", defaultRole + "/composites", null))).isEmpty();

        HttpResponse<String> again = provision(tenant);
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(json(again).path("outcome").asString()).isEqualTo("ALREADY_PROVISIONED");
    }

    @Test
    void anUnreachableAccessServiceLeavesTheTenantActiveAndResumable() {
        String tenant = newTenantKey();
        ACCESS.answerWith(503);
        HttpResponse<String> partial;
        try {
            partial = provision(tenant);
        }
        finally {
            ACCESS.answerWith(200);
        }
        assertThat(partial.statusCode()).as(partial.body()).isEqualTo(202);
        JsonNode body = json(partial);
        com.rollingstone.test.logscan.LogLeakScanner.registerSecret(
                body.path("administrator").path("temporaryPassword").asString());
        assertThat(body.path("tenant").path("status").asString()).isEqualTo("ACTIVE");
        assertThat(provision(tenant).statusCode()).isEqualTo(201);
        assertThat(ACCESS.callsFor(administratorId(tenant))).hasSize(2);
    }

    @Test
    void aFailureAfterActivationKeepsTheTenantActiveAndIsResumed() {
        String tenant = newTenantKey();
        doThrow(new KeycloakException("Client credentials for rollingstone-tenant-service-client", 401))
                .when(workloadTokens).clientCredentials(any(), eq("rollingstone-tenant-service-client"));

        HttpResponse<String> partial = provision(tenant);
        assertThat(partial.statusCode()).isEqualTo(202);
        JsonNode body = json(partial);
        assertThat(body.path("outcome").asString()).isEqualTo("RESUMABLE");
        assertThat(body.path("tenant").path("status").asString()).isEqualTo("ACTIVE");
        assertThat(body.path("administrator").path("temporaryPassword").asString()).isNotBlank();
        com.rollingstone.test.logscan.LogLeakScanner.registerSecret(
                body.path("administrator").path("temporaryPassword").asString());
        assertThat(realmStatus(tenant)).as("an active tenant's realm is never removed").isEqualTo(200);

        org.mockito.Mockito.reset(workloadTokens);
        HttpResponse<String> resumed = provision(tenant);
        assertThat(resumed.statusCode()).isEqualTo(201);
        JsonNode completed = json(resumed);
        assertThat(completed.path("tenant").path("provisioning").path("attempt").asInt()).isEqualTo(1);
        assertThat(completed.path("tenant").path("provisioning").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.path("administrator").isMissingNode() || completed.path("administrator").isNull())
                .as("the password is issued once").isTrue();
        assertThat(completed.path("tenant").path("provisioning").path("steps").valueStream()
                .filter(step -> step.path("step").asString().equals("WORKLOAD_ACCESS")).findFirst().orElseThrow()
                .path("attempts").asInt()).isEqualTo(2);
    }
}

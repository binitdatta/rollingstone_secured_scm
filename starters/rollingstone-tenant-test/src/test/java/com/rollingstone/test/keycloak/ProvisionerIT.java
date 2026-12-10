package com.rollingstone.test.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.List;

import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.rollingstone.keycloak.RealmRenderer;
import com.rollingstone.test.containers.KeycloakAdmin;
import com.rollingstone.test.containers.RepositoryRoot;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.KeycloakTokens;
import com.rollingstone.test.tokens.KeycloakTokens.TokenResponse;

/**
 * The master-realm provisioner (DEV-12): authenticated by the tenant service's JWKS URL, it can create realms and
 * administer the realms it created, and nothing else. A new realm rendered from the template works at once, with no key
 * material in it, and can be deleted again (the compensation of a failed provisioning, D4).
 *
 * <p>Implements: DEV-04, DEV-12; WMS §14 "Provisioning"; FEDRAMP §4 "Administration"; docs/plan/PHASE-3A-SAAS-FOUNDATION.md
 * §2.4 "Tests", AC1 (groundwork).
 */
@ExtendWith(LogLeakCheckExtension.class)
class ProvisionerIT {

    static final String NEW_TENANT = "tenant-p1";

    @Test
    void theProvisionerCreatesRealmsAndAdministersOnlyThoseItCreated() throws Exception {
        String base = RollingstoneKeycloak.baseUrl();
        String masterToken = base + "/realms/master/protocol/openid-connect/token";
        RollingstoneKeycloak.Workload provisioner = RollingstoneKeycloak.provisioner();
        TokenResponse token = KeycloakTokens.clientCredentials(masterToken, provisioner);
        assertThat(token.status()).as(token.body()).isEqualTo(200);
        assertThat(SignedJWT.parse(token.accessToken()).getJWTClaimsSet().getClaim("tenant")).isNull();
        KeycloakAdmin asProvisioner = KeycloakAdmin.withToken(base, token.accessToken());
        KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();
        String account = admin.json(admin.send("GET", "/admin/realms/master/users?exact=true&username=service-account-"
                + RollingstoneKeycloak.PROVISIONER, null)).get(0).get("id").asString();
        assertThat(admin.json(admin.send("GET", "/admin/realms/master/users/" + account + "/role-mappings/realm/composite",
                null)).findValuesAsString("name")).containsExactly("create-realm");

        // Realms it did not create, and the master realm, are out of reach. Keycloak shows any holder of create-realm
        // the realm names (the admin console's realm list), but no settings, keys, users or clients.
        for (String realm : List.of("rollingstone-tenant-a", "rollingstone-platform", "master")) {
            HttpResponse<String> summary = asProvisioner.send("GET", "/admin/realms/" + realm, null);
            if (summary.statusCode() == 200) {
                assertThat(summary.body()).as(realm).doesNotContain("passwordPolicy", "accessTokenLifespan", "components",
                        "\"clients\"", "\"users\"", "failureFactor");
            }
            else {
                assertThat(summary.statusCode()).as(realm).isEqualTo(403);
            }
            for (String part : List.of("users", "clients", "roles", "keys", "components")) {
                String path = "/admin/realms/" + realm + "/" + part;
                assertThat(asProvisioner.send("GET", path, null).statusCode()).as(path).isEqualTo(403);
            }
        }
        assertThat(asProvisioner.send("POST", "/admin/realms/master/clients", "{\"clientId\":\"rollingstone-rogue\"}")
                .statusCode()).isEqualTo(403);

        // It creates a realm from the template: no key material, workload clients by JWKS URL.
        RealmRenderer.Rendered rendered = RealmRenderer.render(
                Files.readString(RepositoryRoot.resolve("infra/keycloak/realm-template.json")), NEW_TENANT,
                List.of(RollingstoneKeycloak.WEB_REDIRECT), List.of(RollingstoneKeycloak.WEB_ORIGIN),
                List.of(RollingstoneKeycloak.RF_REDIRECT), RollingstoneKeycloak.serviceJwksUrls(), List.of(), List.of());
        HttpResponse<String> created = asProvisioner.send("POST", "/admin/realms",
                RollingstoneKeycloak.adaptRealm(rendered.realmJson()));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        try {
            assertThat(get(RollingstoneKeycloak.issuer(NEW_TENANT) + "/.well-known/openid-configuration").statusCode())
                    .isEqualTo(200);
            TokenResponse workload = KeycloakTokens.clientCredentials(KeycloakTokens.tokenEndpoint(NEW_TENANT),
                    RollingstoneKeycloak.serviceKey("tenant"));
            assertThat(workload.status()).as(workload.body()).isEqualTo(200);
            assertThat(SignedJWT.parse(workload.accessToken()).getJWTClaimsSet().getStringClaim("tenant"))
                    .isEqualTo(NEW_TENANT);

            // Keycloak makes the creator administrator of the new realm, and of that realm only.
            KeycloakAdmin refreshed = KeycloakAdmin.withToken(base,
                    KeycloakTokens.clientCredentials(masterToken, provisioner).accessToken());
            assertThat(refreshed.send("GET", "/admin/realms/rollingstone-" + NEW_TENANT + "/users", null).statusCode())
                    .isEqualTo(200);
            assertThat(refreshed.send("GET", "/admin/realms/rollingstone-tenant-b/users", null).statusCode())
                    .isEqualTo(403);
        }
        finally {
            // Compensation (D4): the provisioner deletes a realm it created.
            KeycloakAdmin cleanup = KeycloakAdmin.withToken(base,
                    KeycloakTokens.clientCredentials(masterToken, provisioner).accessToken());
            assertThat(cleanup.send("DELETE", "/admin/realms/rollingstone-" + NEW_TENANT, null).statusCode())
                    .isEqualTo(204);
        }
        assertThat(get(RollingstoneKeycloak.issuer(NEW_TENANT) + "/.well-known/openid-configuration").statusCode())
                .isEqualTo(404);
    }

    @Test
    void theProvisionerNeedsTheTenantServiceKey() {
        RollingstoneKeycloak.provisioner();
        RollingstoneKeycloak.Workload accessKey = RollingstoneKeycloak.serviceKey("access");
        TokenResponse refused = KeycloakTokens.clientCredentials(RollingstoneKeycloak.baseUrl()
                + "/realms/master/protocol/openid-connect/token", new RollingstoneKeycloak.Workload(
                RollingstoneKeycloak.PROVISIONER, accessKey.keyId(), accessKey.keyPair()));
        assertThat(refused.status()).as(refused.body()).isIn(400, 401);
        assertThat(refused.accessToken()).isNull();
    }

    static HttpResponse<String> get(String url) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}

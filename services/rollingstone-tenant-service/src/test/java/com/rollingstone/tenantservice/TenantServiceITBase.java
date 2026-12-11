package com.rollingstone.tenantservice;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.test.containers.KeycloakAdmin;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.logscan.LogLeakScanner;
import com.rollingstone.test.tokens.KeycloakTokens;
import com.rollingstone.test.tokens.TestIssuer;
import com.rollingstone.tenantservice.keycloak.KeycloakAdminClient;
import com.rollingstone.tenantservice.keycloak.WorkloadTokens;

/**
 * Shared setup for the tenant service integration tests:
 * <ul>
 * <li>MySQL 8.4 over TLS with the least-privilege users of {@code infra/local/mysql/rollingstone-users.sql.tmpl};</li>
 * <li>RabbitMQ with the topology of {@code infra/rabbitmq/definitions.json.tmpl}, as {@code rollingstone-tenant-service};</li>
 * <li>Keycloak 26 with the master-realm provisioner created as {@code setup.sh platform} creates it, trusting this
 * service's key through its JWKS URL (served by the test kit's stand-in for {@code /actuator/jwks}).</li>
 * </ul>
 * Platform tokens come from a test issuer serving the {@code rollingstone-platform} realm path: the real platform
 * operator signs in with a passkey, which a test cannot do (the realm itself is tested in {@code PlatformRealmIT};
 * the browser sign-in in the Phase 3a end-to-end tests). Keycloak calls are spied on, so a test can make one fail.
 * Every subclass shares one application context.
 */
@SpringBootTest(classes = RollingstoneTenantServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
abstract class TenantServiceITBase {

    static final String USERS_TEMPLATE = "infra/local/mysql/rollingstone-users.sql.tmpl";
    static final Map<String, String> DB = RollingstoneMySql.provisionFromTemplate(USERS_TEMPLATE);
    static final TestIssuer PLATFORM = new TestIssuer("platform");
    static final StubAccessService ACCESS = new StubAccessService();
    static final JsonMapper JSON = new JsonMapper();
    static final String AUDIENCE = "rollingstone-tenant-service";

    /** The key ID of the service's workload key, as Keycloak sees it at /actuator/jwks. */
    static String serviceKeyId() {
        return RollingstoneKeycloak.serviceKey("tenant").keyId();
    }

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        RollingstoneKeycloak.provisioner();
        RollingstoneKeycloak.Workload key = RollingstoneKeycloak.serviceKey("tenant");
        Path pem = Files.createTempFile("rollingstone-tenant-service", ".pem",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        pem.toFile().deleteOnExit();
        try (PemWriter writer = new PemWriter(Files.newBufferedWriter(pem))) { // PKCS#8, as bootstrap.sh writes it
            writer.writeObject(new PemObject("PRIVATE KEY", key.keyPair().getPrivate().getEncoded()));
        }
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_tenant"));
        registry.add("spring.datasource.username", () -> "rs_tenant_app");
        registry.add("spring.datasource.password", () -> DB.get("TENANT_APP_PASSWORD"));
        registry.add("spring.flyway.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_tenant"));
        registry.add("spring.flyway.user", () -> "rs_tenant_migrator");
        registry.add("spring.flyway.password", () -> DB.get("TENANT_MIGRATOR_PASSWORD"));
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-tenant-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_TENANT_PASSWORD"));
        registry.add("rollingstone.security.keycloak-url", RollingstoneKeycloak::baseUrl);
        registry.add("rollingstone.security.platform-issuer-uri", PLATFORM::issuer);
        registry.add("rollingstone.security.client.signing-key-location", pem::toString);
        registry.add("rollingstone.security.client.key-id", key::keyId);
        registry.add("rollingstone.tenant.realm.web-redirect-uris", () -> RollingstoneKeycloak.WEB_REDIRECT);
        registry.add("rollingstone.tenant.realm.web-origins", () -> RollingstoneKeycloak.WEB_ORIGIN);
        registry.add("rollingstone.tenant.realm.rf-redirect-uris", () -> RollingstoneKeycloak.RF_REDIRECT);
        RollingstoneKeycloak.serviceJwksUrls().forEach((context, url) ->
                registry.add("rollingstone.tenant.realm.service-jwks-urls." + context, () -> url));
        registry.add("rollingstone.tenant.realm.rsa-key-size",
                () -> System.getProperty("rollingstone.test.realm-rsa-key-size", "3072"));
        registry.add("rollingstone.tenant.access-url", ACCESS::url);
        registry.add("rollingstone.audit.relay-enabled", () -> "true");
        registry.add("server.port", () -> "0");
        registry.add("management.server.port", () -> "0");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @MockitoSpyBean
    KeycloakAdminClient keycloak;

    @MockitoSpyBean
    WorkloadTokens workloadTokens;

    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    final KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();

    @AfterEach
    void resetSpies() {
        Mockito.reset(keycloak, workloadTokens);
    }

    /** A platform operator's token: no tenant claim (DEV-12 point 2). */
    static String operatorToken() {
        return platformToken("platform-operator");
    }

    static String platformToken(String... roles) {
        return PLATFORM.token(AUDIENCE, "openid profile", claims -> claims.claim("tenant", null)
                .claim("actor_type", "human").subject("operator-" + UUID.randomUUID())
                .claim("realm_access", Map.of("roles", List.of(roles))));
    }

    /** A new, unused tenant key. */
    static String newTenantKey() {
        return "t-" + UUID.randomUUID().toString().substring(0, 8);
    }

    static Map<String, Object> provisionBody(String tenantKey) {
        return Map.of("tenantKey", tenantKey, "displayName", "Synthetic " + tenantKey);
    }

    HttpResponse<String> provision(String tenantKey) {
        return post("/v1/platform/tenants", operatorToken(), provisionBody(tenantKey), "Idempotency-Key", "test-" + UUID.randomUUID());
    }

    /** Provisions a tenant and fails the test unless every step completed. Returns the response body. */
    JsonNode provisioned(String tenantKey) {
        HttpResponse<String> response = provision(tenantKey);
        if (response.statusCode() != 201) {
            throw new AssertionError("Provisioning " + tenantKey + ": " + response.statusCode() + " " + response.body());
        }
        JsonNode body = json(response);
        if (body.path("administrator").has("temporaryPassword")) {
            LogLeakScanner.registerSecret(body.path("administrator").path("temporaryPassword").asString());
        }
        return body;
    }

    /**
     * A non-privileged synthetic person in a provisioned realm, signed in through Authorization Code + PKCE on
     * rollingstone-web. Added here with the test container's bootstrap administrator; in Phase 3a users come from
     * provisioning and the access service, never from this service.
     */
    String personToken(String tenantKey) {
        String realm = "rollingstone-" + tenantKey;
        String username = "controller." + tenantKey;
        String password = "test-" + UUID.randomUUID().toString().replace("-", "");
        LogLeakScanner.registerSecret(password);
        admin.require(admin.send("POST", "/admin/realms/" + realm + "/users", """
                {"username": "%s", "enabled": true, "email": "%s@%s.rollingstone.test", "emailVerified": true,
                 "firstName": "Test", "lastName": "Controller",
                 "credentials": [{"type": "password", "value": "%s", "temporary": false}]}"""
                .formatted(username, username, tenantKey, password)), 201);
        String userId = admin.json(admin.send("GET", "/admin/realms/" + realm + "/users?exact=true&username=" + username,
                null)).get(0).get("id").asString();
        String role = admin.send("GET", "/admin/realms/" + realm + "/roles/inventory-controller", null).body();
        admin.require(admin.send("POST", "/admin/realms/" + realm + "/users/" + userId + "/role-mappings/realm",
                "[" + role + "]"), 204);
        KeycloakTokens.Pkce pkce = KeycloakTokens.Pkce.create();
        HttpClient browser = KeycloakTokens.browser();
        KeycloakTokens.LoginResult login = KeycloakTokens.login(browser, tenantKey, "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", pkce, username, password);
        String code = login.code().orElseThrow(() -> new AssertionError("No code for " + username + " (" + login.status() + ")"));
        String token = KeycloakTokens.exchangeCode(browser, tenantKey, "rollingstone-web", RollingstoneKeycloak.WEB_REDIRECT,
                code, pkce.verifier(), null).accessToken();
        if (token == null) {
            throw new AssertionError("No token for " + username);
        }
        return token;
    }

    HttpResponse<String> post(String path, String token, Object body, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : JSON.writeValueAsString(body)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return send(request.build());
    }

    HttpResponse<String> get(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return send(request.build());
    }

    HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    /** The Keycloak ID of the tenant's first administrator. */
    String administratorId(String tenantKey) {
        return admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenantKey
                + "/users?exact=true&username=administrator", null)).get(0).get("id").asString();
    }

    int realmStatus(String tenantKey) {
        return admin.send("GET", "/admin/realms/rollingstone-" + tenantKey, null).statusCode();
    }

    long count(String sql, Object... params) {
        JdbcClient.StatementSpec statement = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            statement = statement.param(i + 1, params[i]);
        }
        return statement.query(Long.class).single();
    }
}

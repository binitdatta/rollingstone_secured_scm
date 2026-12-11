package com.rollingstone.access;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.test.containers.KeycloakAdmin;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.containers.TenantEvents;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.logscan.LogLeakScanner;
import com.rollingstone.test.tokens.KeycloakTokens;
import com.rollingstone.test.tokens.TestRealms;

/**
 * Shared setup for the access service integration tests:
 * <ul>
 * <li>MySQL 8.4 over TLS with the least-privilege users of {@code infra/local/mysql/rollingstone-users.sql.tmpl};</li>
 * <li>RabbitMQ with the topology of {@code infra/rabbitmq/definitions.json.tmpl}, as {@code rollingstone-access-service};</li>
 * <li>Keycloak 26 with the template realms {@code rollingstone-tenant-a} and {@code -b}, whose
 * {@code rollingstone-access-service-client} trusts this service's key through its JWKS URL. The service calls their
 * Admin API for real.</li>
 * </ul>
 * Administrator tokens come from {@link TestRealms}, stand-ins for the tenant realms: the real tenant administrator
 * signs in with a passkey (the role is privileged), which a test cannot do. The tenant stream says which of those
 * issuers are trusted, exactly as the tenant service publishes it. Every subclass shares one application context.
 */
@SpringBootTest(classes = RollingstoneAccessServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
abstract class AccessITBase {

    static final String USERS_TEMPLATE = "infra/local/mysql/rollingstone-users.sql.tmpl";
    static final Map<String, String> DB = RollingstoneMySql.provisionFromTemplate(USERS_TEMPLATE);
    static final TestRealms REALMS = new TestRealms();
    static final JsonMapper JSON = new JsonMapper();
    static final String AUDIENCE = "rollingstone-access-service";
    static final String ADMIN_ROLE = "tenant-administrator";

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        RollingstoneKeycloak.Workload key = RollingstoneKeycloak.serviceKey("access");
        Path pem = Files.createTempFile("rollingstone-access-service", ".pem",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        pem.toFile().deleteOnExit();
        try (PemWriter writer = new PemWriter(Files.newBufferedWriter(pem))) { // PKCS#8, as bootstrap.sh writes it
            writer.writeObject(new PemObject("PRIVATE KEY", key.keyPair().getPrivate().getEncoded()));
        }
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_access"));
        registry.add("spring.datasource.username", () -> "rs_access_app");
        registry.add("spring.datasource.password", () -> DB.get("ACCESS_APP_PASSWORD"));
        registry.add("spring.flyway.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_access"));
        registry.add("spring.flyway.user", () -> "rs_access_migrator");
        registry.add("spring.flyway.password", () -> DB.get("ACCESS_MIGRATOR_PASSWORD"));
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-access-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_ACCESS_PASSWORD"));
        // Trusted issuers come from the tenant stream (Phase 3a §2.2); here they are the stand-in realms.
        TenantEvents.activated(REALMS.baseUrl(), "tenant-a");
        TenantEvents.activated(REALMS.baseUrl(), "tenant-b");
        registry.add("rollingstone.security.keycloak-url", REALMS::baseUrl);
        registry.add("rollingstone.access.keycloak-url", RollingstoneKeycloak::baseUrl);
        registry.add("rollingstone.security.client.signing-key-location", pem::toString);
        registry.add("rollingstone.security.client.key-id", key::keyId);
        registry.add("rollingstone.audit.relay-enabled", () -> "true");
        registry.add("server.port", () -> "0");
        registry.add("management.server.port", () -> "0");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    final KeycloakAdmin admin = KeycloakAdmin.bootstrapAdmin();

    /** A tenant administrator of the tenant, with a subject of its own. */
    static String administrator(String tenantKey) {
        return REALMS.human(tenantKey, UUID.randomUUID().toString(), AUDIENCE, ADMIN_ROLE);
    }

    /** A synthetic person in the tenant's realm, created with the test container's bootstrap administrator. */
    record Person(String id, String username, String password) {
    }

    Person newPerson(String tenantKey, String... roles) {
        String realm = "rollingstone-" + tenantKey;
        String username = "person-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "test-" + UUID.randomUUID().toString().replace("-", "");
        LogLeakScanner.registerSecret(password);
        admin.require(admin.send("POST", "/admin/realms/" + realm + "/users", """
                {"username": "%s", "enabled": true, "email": "%s@%s.rollingstone.test", "emailVerified": true,
                 "firstName": "Test", "lastName": "Person",
                 "credentials": [{"type": "password", "value": "%s", "temporary": false}]}"""
                .formatted(username, username, tenantKey, password)), 201);
        String id = admin.json(admin.send("GET", "/admin/realms/" + realm + "/users?exact=true&username=" + username,
                null)).get(0).get("id").asString();
        for (String role : roles) {
            String representation = admin.send("GET", "/admin/realms/" + realm + "/roles/" + role, null).body();
            admin.require(admin.send("POST", "/admin/realms/" + realm + "/users/" + id + "/role-mappings/realm",
                    "[" + representation + "]"), 204);
        }
        return new Person(id, username, password);
    }

    /** Signs the person in on rollingstone-web (Authorization Code + PKCE) and returns the token response. */
    KeycloakTokens.TokenResponse signIn(String tenantKey, Person person) {
        KeycloakTokens.Pkce pkce = KeycloakTokens.Pkce.create();
        HttpClient browser = KeycloakTokens.browser();
        KeycloakTokens.LoginResult login = KeycloakTokens.login(browser, tenantKey, "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, "openid", pkce, person.username(), person.password());
        String code = login.code().orElseThrow(() -> new AssertionError("No code for " + person.username()
                + " (" + login.status() + ")"));
        return KeycloakTokens.exchangeCode(browser, tenantKey, "rollingstone-web", RollingstoneKeycloak.WEB_REDIRECT,
                code, pkce.verifier(), null);
    }

    JsonNode keycloakUser(String tenantKey, String id) {
        return admin.json(admin.send("GET", "/admin/realms/rollingstone-" + tenantKey + "/users/" + id, null));
    }

    HttpResponse<String> get(String path, String token) {
        return send(request(path, token).GET().build());
    }

    HttpResponse<String> put(String path, String token, Object body, String... headers) {
        HttpRequest.Builder request = request(path, token, headers).header("Content-Type", "application/json")
                .PUT(body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        return send(request.build());
    }

    HttpResponse<String> post(String path, String token, String... headers) {
        return send(request(path, token, headers).POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    HttpResponse<String> delete(String path, String token) {
        return send(request(path, token).DELETE().build());
    }

    private HttpRequest.Builder request(String path, String token, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return request;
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

    static Map<String, Object> scopes(Map<?, ?>... grants) {
        return Map.of("scopes", java.util.List.of(grants));
    }

    long count(String sql, Object... params) {
        JdbcClient.StatementSpec statement = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            statement = statement.param(i + 1, params[i]);
        }
        return statement.query(Long.class).single();
    }
}

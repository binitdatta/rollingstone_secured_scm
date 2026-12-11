package com.rollingstone.masterdata;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.test.containers.AccessEvents;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.containers.TenantEvents;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.TestRealms;

/**
 * Shared setup for the master-data service integration tests:
 * <ul>
 * <li>MySQL 8.4 over TLS with the least-privilege users of {@code infra/local/mysql/rollingstone-users.sql.tmpl};</li>
 * <li>RabbitMQ with the topology of {@code infra/rabbitmq/definitions.json.tmpl}, as {@code rollingstone-masterdata-service};
 * scopes arrive as the access service publishes them, on {@code rollingstone.access.events.masterdata}.</li>
 * </ul>
 * Tokens come from {@link TestRealms}, stand-ins for the tenant realms; the tenant stream says which are trusted.
 * Every subclass shares one application context.
 */
@SpringBootTest(classes = RollingstoneMasterDataServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
abstract class MasterDataITBase {

    static final String USERS_TEMPLATE = "infra/local/mysql/rollingstone-users.sql.tmpl";
    static final Map<String, String> DB = RollingstoneMySql.provisionFromTemplate(USERS_TEMPLATE);
    static final TestRealms REALMS = new TestRealms();
    static final JsonMapper JSON = new JsonMapper();
    static final String AUDIENCE = "rollingstone-masterdata-service";
    static final String MAINTAINER = "master-data-maintainer";
    static final String APPROVER = "master-data-approver";
    private static final AtomicLong VERSION = new AtomicLong(System.currentTimeMillis());

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_masterdata"));
        registry.add("spring.datasource.username", () -> "rs_masterdata_app");
        registry.add("spring.datasource.password", () -> DB.get("MASTERDATA_APP_PASSWORD"));
        registry.add("spring.flyway.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_masterdata"));
        registry.add("spring.flyway.user", () -> "rs_masterdata_migrator");
        registry.add("spring.flyway.password", () -> DB.get("MASTERDATA_MIGRATOR_PASSWORD"));
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-masterdata-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_MASTERDATA_PASSWORD"));
        TenantEvents.activated(REALMS.baseUrl(), "tenant-a");
        TenantEvents.activated(REALMS.baseUrl(), "tenant-b");
        registry.add("rollingstone.security.keycloak-url", REALMS::baseUrl);
        registry.add("rollingstone.audit.relay-enabled", () -> "true");
        registry.add("server.port", () -> "0");
        registry.add("management.server.port", () -> "0");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** A person of the tenant with these roles, whose scope (as published by the access service) is these grants. */
    record Person(String subject, String token) {
    }

    Person person(String tenantKey, List<AccessEvents.Grant> grants, String... roles) {
        String subject = UUID.randomUUID().toString();
        scope(tenantKey, subject, "UserScopeChanged", "ACTIVE", grants);
        return new Person(subject, REALMS.human(tenantKey, subject, AUDIENCE, roles));
    }

    /** A maker with tenant-wide scope. */
    Person maintainer(String tenantKey) {
        return person(tenantKey, List.of(AccessEvents.Grant.facility("ALL")), MAINTAINER);
    }

    /** A checker with tenant-wide scope. */
    Person approver(String tenantKey) {
        return person(tenantKey, List.of(AccessEvents.Grant.facility("ALL")), APPROVER);
    }

    /** Publishes a scope event as the access service does, and waits until this service's projection has it. */
    void scope(String tenantKey, String subject, String eventType, String status, List<AccessEvents.Grant> grants) {
        long version = VERSION.incrementAndGet();
        AccessEvents.publish(eventType, tenantKey, subject, status, grants, version);
        Instant deadline = Instant.now().plusSeconds(20);
        while (count("SELECT COUNT(*) FROM user_scope_projection WHERE tenant_id = ? AND aggregate_id = ?"
                + " AND aggregate_version = ?", tenantKey, subject, version) == 0) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("The scope projection did not receive " + eventType + " for " + subject);
            }
            pause(50);
        }
    }

    /** A new partner of this type; a supplier, carrier or owner is activated by {@code approver}. Returns its ID. */
    String partner(String tenantKey, Person maker, Person checker, String type) {
        String id = type.substring(0, 3) + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        HttpResponse<String> created = require(post("/v1/masterdata/partners", maker.token(), Map.of("partnerId", id,
                "type", type, "name", "Synthetic " + type + " " + id)), 201);
        JsonNode pending = json(created).get("pendingChangeRequestId");
        if (pending != null && !pending.isNull()) {
            String path = "/v1/masterdata/change-requests/" + pending.asString();
            require(post(path + "/approve", checker.token(), Map.of(), "If-Match",
                    etag(require(get(path, checker.token()), 200))), 200);
        }
        return id;
    }

    /** An active inventory owner. */
    String owner(String tenantKey, Person maker, Person checker) {
        return partner(tenantKey, maker, checker, "INVENTORY_OWNER");
    }

    /** An item of {@code ownerId} with base unit EA and a case of 12, returning its ETag. */
    String item(String token, String ownerId, String sku) {
        return etag(require(post("/v1/masterdata/items", token, Map.of("ownerId", ownerId, "sku", sku,
                "description", "Synthetic item " + sku, "baseUom", "EA",
                "uomConversions", List.of(Map.of("uom", "CS", "baseUnits", 12)))), 201));
    }

    static String newSku() {
        return "SKU-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    /** A GS1 number of {@code length} digits with a valid check digit: a GTIN-13 or a GLN at 13. */
    static String gs1(int length) {
        StringBuilder body = new StringBuilder();
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        body.append(1 + random.nextInt(9));
        while (body.length() < length - 1) {
            body.append(random.nextInt(10));
        }
        return body.toString() + com.rollingstone.masterdata.domain.Gs1.checkDigit(body.toString());
    }

    static String etag(HttpResponse<String> response) {
        return response.headers().firstValue("ETag").orElseThrow(() -> new AssertionError("No ETag: " + response.body()));
    }

    static HttpResponse<String> require(HttpResponse<String> response, int status) {
        if (response.statusCode() != status) {
            throw new AssertionError("Expected " + status + ", got " + response.statusCode() + ": " + response.body());
        }
        return response;
    }

    HttpResponse<String> get(String path, String token) {
        return send(request(path, token).GET().build());
    }

    HttpResponse<String> post(String path, String token, Object body, String... headers) {
        return send(request(path, token, headers).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build());
    }

    HttpResponse<String> put(String path, String token, Object body, String... headers) {
        return send(request(path, token, headers).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build());
    }

    private HttpRequest.Builder request(String path, String token, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofMinutes(2));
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

    long count(String sql, Object... params) {
        JdbcClient.StatementSpec statement = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            statement = statement.param(i + 1, params[i]);
        }
        return statement.query(Long.class).single();
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}

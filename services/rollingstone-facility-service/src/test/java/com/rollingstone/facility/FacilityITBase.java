package com.rollingstone.facility;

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
 * Shared setup for the facility service integration tests:
 * <ul>
 * <li>MySQL 8.4 over TLS with the least-privilege users of {@code infra/local/mysql/rollingstone-users.sql.tmpl};</li>
 * <li>RabbitMQ with the topology of {@code infra/rabbitmq/definitions.json.tmpl}, as {@code rollingstone-facility-service};
 * scopes arrive as the access service publishes them, on {@code rollingstone.access.events.facility}.</li>
 * </ul>
 * Tokens come from {@link TestRealms}, stand-ins for the tenant realms; the tenant stream says which are trusted.
 * Every subclass shares one application context.
 */
@SpringBootTest(classes = RollingstoneFacilityServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
abstract class FacilityITBase {

    static final String USERS_TEMPLATE = "infra/local/mysql/rollingstone-users.sql.tmpl";
    static final Map<String, String> DB = RollingstoneMySql.provisionFromTemplate(USERS_TEMPLATE);
    static final TestRealms REALMS = new TestRealms();
    static final JsonMapper JSON = new JsonMapper();
    static final String AUDIENCE = "rollingstone-facility-service";
    static final String ADMIN_ROLE = "tenant-administrator";
    private static final AtomicLong VERSION = new AtomicLong(System.currentTimeMillis());

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_facility"));
        registry.add("spring.datasource.username", () -> "rs_facility_app");
        registry.add("spring.datasource.password", () -> DB.get("FACILITY_APP_PASSWORD"));
        registry.add("spring.flyway.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_facility"));
        registry.add("spring.flyway.user", () -> "rs_facility_migrator");
        registry.add("spring.flyway.password", () -> DB.get("FACILITY_MIGRATOR_PASSWORD"));
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-facility-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_FACILITY_PASSWORD"));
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

    Person administrator(String tenantKey, String... facilities) {
        return person(tenantKey, java.util.Arrays.stream(facilities).map(AccessEvents.Grant::facility).toList(),
                ADMIN_ROLE);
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

    static AccessEvents.Grant zone(String facility, String zone) {
        return new AccessEvents.Grant(facility, zone, null);
    }

    /** A warehouse with building B1 and the given zones (type RESERVE unless named *PICK*), returning its ETag. */
    String warehouse(String token, String warehouseId, String... zones) {
        HttpResponse<String> created = post("/v1/facility/warehouses", token, Map.of("warehouseId", warehouseId,
                "name", "Synthetic " + warehouseId, "timeZone", "America/Chicago"));
        require(created, 201);
        String etag = post("/v1/facility/warehouses/" + warehouseId + "/buildings", token,
                Map.of("code", "B1", "name", "Building 1"), "If-Match", etag(created)).headers().firstValue("ETag")
                .orElseThrow();
        for (String zone : zones) {
            HttpResponse<String> added = post("/v1/facility/warehouses/" + warehouseId + "/zones", token,
                    Map.of("code", zone, "buildingCode", "B1", "type", zone.contains("PICK") ? "FORWARD_PICK" : "RESERVE",
                            "name", "Zone " + zone), "If-Match", etag);
            require(added, 201);
            etag = etag(added);
        }
        return etag;
    }

    /** One location in a zone, returning its ETag. */
    String location(String token, String warehouseId, String zone, String code) {
        HttpResponse<String> created = post("/v1/facility/warehouses/" + warehouseId + "/locations", token,
                Map.of("code", code, "zoneCode", zone));
        require(created, 201);
        return etag(created);
    }

    static String newWarehouseId() {
        return "WH-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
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

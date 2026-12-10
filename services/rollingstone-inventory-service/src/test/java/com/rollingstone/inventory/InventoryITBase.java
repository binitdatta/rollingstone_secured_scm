package com.rollingstone.inventory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.KeycloakTokens;

/**
 * Shared setup for the inventory service integration tests: MySQL 8.4 over TLS with the least-privilege users from
 * {@code infra/local/mysql/rollingstone-users.sql.tmpl} (Flyway as the migration user, the service as the DML-only
 * runtime user), Keycloak 26 with both tenant realms, and RabbitMQ with the topology and least-privilege users of
 * {@code infra/rabbitmq/definitions.json.tmpl} (ADR-0005). Every subclass shares one application context.
 * The audit relay runs as in production; the domain-event relay is triggered by the tests.
 */
@SpringBootTest(classes = RollingstoneInventoryServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
abstract class InventoryITBase {

    static final String USERS_TEMPLATE = "infra/local/mysql/rollingstone-users.sql.tmpl";
    static final Map<String, String> DB = RollingstoneMySql.provisionFromTemplate(USERS_TEMPLATE);
    static final JsonMapper JSON = new JsonMapper();

    static final String INBOUND = "rollingstone-inbound-service-client";
    static final String WAVE = "rollingstone-wave-planning-service-client";
    static final String AGENT = "rollingstone-replenishment-agent-client";

    private static final Map<String, CachedToken> TOKENS = new ConcurrentHashMap<>();

    record CachedToken(String value, Instant fetchedAt) {
    }

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_inventory"));
        registry.add("spring.datasource.username", () -> "rs_inventory_app");
        registry.add("spring.datasource.password", () -> DB.get("INVENTORY_APP_PASSWORD"));
        registry.add("spring.flyway.url", () -> RollingstoneMySql.jdbcUrl("rollingstone_inventory"));
        registry.add("spring.flyway.user", () -> "rs_inventory_migrator");
        registry.add("spring.flyway.password", () -> DB.get("INVENTORY_MIGRATOR_PASSWORD"));
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-inventory-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_INVENTORY_PASSWORD"));
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", () -> "tenant-a");
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", () -> RollingstoneKeycloak.issuer("tenant-a"));
        registry.add("rollingstone.security.trusted-issuers[1].tenant-key", () -> "tenant-b");
        registry.add("rollingstone.security.trusted-issuers[1].issuer-uri", () -> RollingstoneKeycloak.issuer("tenant-b"));
        registry.add("rollingstone.audit.relay-enabled", () -> "true");
        registry.add("rollingstone.messaging.outbox.relay-enabled", () -> "false");
        registry.add("server.port", () -> "0");
        registry.add("management.server.port", () -> "0");
    }

    @LocalServerPort
    int port;

    @LocalManagementPort
    int managementPort;

    @Autowired
    JdbcClient jdbc;

    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** A workload token (private_key_jwt client credentials), cached for four of its five minutes. */
    static String serviceToken(String tenant, String client) {
        return token(tenant + "/" + client, () -> KeycloakTokens.clientCredentials(tenant, client).accessToken());
    }

    /** A human token (Authorization Code + PKCE on rollingstone-web). */
    static String humanToken(String tenant, String persona) {
        return token(tenant + "/human/" + persona, () -> KeycloakTokens.authorizationCode(tenant, "rollingstone-web",
                RollingstoneKeycloak.WEB_REDIRECT, persona, null).accessToken());
    }

    private static String token(String key, java.util.function.Supplier<String> fetch) {
        CachedToken cached = TOKENS.get(key);
        if (cached == null || cached.fetchedAt().isBefore(Instant.now().minusSeconds(240))) {
            String value = fetch.get();
            if (value == null) {
                throw new IllegalStateException("No token for " + key);
            }
            cached = new CachedToken(value, Instant.now());
            TOKENS.put(key, cached);
        }
        return cached.value();
    }

    HttpResponse<String> post(String path, String token, String idempotencyKey, Object body, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : JSON.writeValueAsString(body)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return send(request.build());
    }

    HttpResponse<String> get(String path, String token, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        for (int i = 0; i + 1 < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return send(request.build());
    }

    HttpResponse<String> management(String path) {
        return send(HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + path)).GET().build());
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

    static String key() {
        return "test-" + UUID.randomUUID();
    }

    static String sku() {
        return "SKU-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    static Map<String, Object> receipt(String sku, long quantity) {
        return Map.of("warehouseId", "WH-1", "ownerId", "OWNER-1", "sku", sku, "locationId", "A-01-01",
                "disposition", "AVAILABLE", "uom", "EA", "quantity", quantity, "reference", "ASN-" + sku);
    }

    /** Receives stock as tenant's inbound workload and returns the balance ID. */
    String receive(String tenant, String sku, long quantity) {
        HttpResponse<String> response = post("/v1/inventory/receipts", serviceToken(tenant, INBOUND), key(),
                receipt(sku, quantity));
        if (response.statusCode() != 201) {
            throw new IllegalStateException("Receipt failed: " + response.statusCode() + " " + response.body());
        }
        return json(response).get("balanceId").asString();
    }

    static Map<String, Object> reservation(String balanceId, long quantity, boolean allowPartial) {
        return Map.of("balanceId", balanceId, "quantity", quantity, "demandReference", "WAVE-" + UUID.randomUUID(),
                "allowPartial", allowPartial);
    }

    HttpResponse<String> reserve(String tenant, String balanceId, long quantity, boolean allowPartial) {
        return post("/v1/inventory/reservations", serviceToken(tenant, WAVE), key(),
                reservation(balanceId, quantity, allowPartial));
    }

    /** Reads quantities straight from the database, bypassing the service, as a test oracle. */
    long[] quantities(String balanceId) {
        return jdbc.sql("SELECT on_hand, reserved FROM inventory_balance WHERE id = :id").param("id", balanceId)
                .query((rs, n) -> new long[] { rs.getLong(1), rs.getLong(2) }).single();
    }

    long count(String sql, Object... params) {
        JdbcClient.StatementSpec statement = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            statement = statement.param(i + 1, params[i]);
        }
        return statement.query(Long.class).single();
    }
}

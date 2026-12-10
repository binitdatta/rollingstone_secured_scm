package com.rollingstone.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.amqp.autoconfigure.RabbitProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.fixture.AuditFixtureApplication;
import com.rollingstone.audit.fixture.SwitchablePublisher;
import com.rollingstone.audit.relay.AuditOutboxRelay;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;

import com.rollingstone.audit.relay.RabbitAuditEventPublisher;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.TestIssuer;

/**
 * Phase 2 AC7 at the starter level, against MySQL 8.4 (TLS) and RabbitMQ (ADR-0005): audit in the same transaction,
 * 401/403 auditing, relay to the {@code rollingstone.audit} exchange of the audit-only vhost with publisher confirms,
 * failure alerting (health DOWN and
 * {@code rollingstone_audit_relay_failures_total}) and no tokens or secrets in log output.
 */
@SpringBootTest(classes = { AuditFixtureApplication.class, AuditIT.Publisher.class },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
class AuditIT {

    static final String SCHEMA = "rollingstone_audit_fixture";
    static final String AUDIENCE = "rollingstone-audit-fixture";
    static final TestIssuer TENANT_A = new TestIssuer("tenant-a");
    static final JsonMapper JSON = new JsonMapper();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        RollingstoneMySql.Credentials owner = RollingstoneMySql.provisionSchemaOwner(SCHEMA, "rs_audit_fixture");
        String ddl = new String(AuditIT.class.getResourceAsStream("/com/rollingstone/audit/db/audit_outbox.sql")
                .readAllBytes(), StandardCharsets.UTF_8).replaceAll("(?m)^--.*$", "");
        RollingstoneMySql.executeAsRoot("USE " + SCHEMA, "DROP TABLE IF EXISTS audit_outbox",
                "DROP TABLE IF EXISTS counter_event", ddl,
                "CREATE TABLE counter_event (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(64) NOT NULL,"
                        + " name VARCHAR(64) NOT NULL)");
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl(SCHEMA));
        registry.add("spring.datasource.username", owner::username);
        registry.add("spring.datasource.password", owner::password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        // A least-privilege publisher from infra/rabbitmq/definitions.json.tmpl: it may write to the audit exchange only.
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-inventory-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_INVENTORY_PASSWORD"));
        registry.add("spring.rabbitmq.virtual-host", () -> RollingstoneRabbitMq.BUSINESS_VHOST);
        registry.add("rollingstone.security.service-name", () -> AUDIENCE);
        registry.add("rollingstone.security.audience", () -> AUDIENCE);
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", TENANT_A::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", TENANT_A::issuer);
        registry.add("rollingstone.audit.relay-enabled", () -> "false");
        registry.add("rollingstone.audit.write-failure-window", () -> "2s");
        registry.add("management.server.port", () -> "0");
    }

    @TestConfiguration
    static class Publisher {

        @Bean
        SwitchablePublisher switchablePublisher(RabbitProperties rabbit) {
            return new SwitchablePublisher(new RabbitAuditEventPublisher(address(rabbit, RollingstoneRabbitMq.AUDIT_VHOST),
                    AUDIENCE, Duration.ofSeconds(10)));
        }
    }

    @AfterAll
    static void stopIssuer() {
        TENANT_A.close();
    }

    @LocalServerPort
    int port;

    @LocalManagementPort
    int managementPort;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AuditOutboxRelay relay;

    @Autowired
    SwitchablePublisher publisher;

    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void clean() {
        publisher.setFailing(false);
        RollingstoneMySql.executeAsRoot("DELETE FROM " + SCHEMA + ".audit_outbox", "DELETE FROM " + SCHEMA + ".counter_event");
    }

    @Test
    void stateChangeAndItsAuditEventCommitTogetherWithEveryRequiredField() throws Exception {
        String correlationId = "cid-" + UUID.randomUUID();
        HttpResponse<String> response = post("/v1/fixture/counters/alpha", token("inventory.receive"), correlationId);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(counterRows("alpha")).isEqualTo(1);

        JsonNode event = singleEvent("domain-action", "SUCCESS");
        for (String field : List.of("eventId", "timestamp", "tenant", "subject", "client", "actorType", "service",
                "eventType", "action", "resource", "authorizationDecision", "policyVersion", "outcome", "sourceIp",
                "correlationId", "authMethod")) {
            assertThat(event.hasNonNull(field)).as(field).isTrue();
        }
        assertThat(event.get("tenant").asString()).isEqualTo("tenant-a");
        assertThat(event.get("action").asString()).isEqualTo("fixture.increment");
        assertThat(event.get("resource").asString()).isEqualTo("counter/alpha");
        assertThat(event.get("actorType").asString()).isEqualTo("SERVICE");
        assertThat(event.get("correlationId").asString()).isEqualTo(correlationId);
        assertThat(event.get("authMethod").asString()).startsWith("jwt-bearer");
        assertThat(event.toString()).doesNotContain("eyJ");
        assertThat(jdbc.sql("SELECT tenant_id FROM audit_outbox WHERE event_type = 'domain-action'")
                .query(String.class).single()).isEqualTo("tenant-a");
        assertThat(singleEvent("authentication", "SUCCESS").get("tenant").asString()).isEqualTo("tenant-a");
    }

    @Test
    void failedOperationRollsBackAndIsAuditedAsFailure() throws Exception {
        HttpResponse<String> response = post("/v1/fixture/counters/beta?fail=true", token("inventory.receive"), null);
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("fixture failure");
        assertThat(counterRows("beta")).isZero();
        assertThat(singleEvent("domain-action", "FAILURE").get("reason").asString()).isEqualTo("IllegalStateException");
        assertThat(events("domain-action", "SUCCESS")).isEmpty();
    }

    @Test
    void aFailureInsideACallersTransactionIsStillAuditedOnItsOwnConnection() throws Exception {
        double failuresBefore = metric("rollingstone_audit_write_failures_total");
        HttpResponse<String> response = post("/v1/fixture/counters/gamma?fail=true&nested=true", token("inventory.receive"),
                null);
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(counterRows("gamma")).isZero();
        assertThat(events("domain-action", "FAILURE")).anySatisfy(event ->
                assertThat(event.get("resource").asString()).isEqualTo("counter/gamma"));
        assertThat(metric("rollingstone_audit_write_failures_total")).isEqualTo(failuresBefore);
    }

    @Test
    void whenTheAuditWriteFailsTheChangeRollsBackAndAnAlertIsRaised() throws Exception {
        double failuresBefore = metric("rollingstone_audit_write_failures_total");
        RollingstoneMySql.executeAsRoot("RENAME TABLE " + SCHEMA + ".audit_outbox TO " + SCHEMA + ".audit_outbox_moved");
        try {
            HttpResponse<String> response = post("/v1/fixture/counters/gamma", token("inventory.receive"), null);
            assertThat(response.statusCode()).isEqualTo(500);
            assertThat(counterRows("gamma")).isZero();
            assertThat(metric("rollingstone_audit_write_failures_total")).isGreaterThan(failuresBefore);
            assertThat(health()).isEqualTo(503);
        }
        finally {
            RollingstoneMySql.executeAsRoot("RENAME TABLE " + SCHEMA + ".audit_outbox_moved TO " + SCHEMA + ".audit_outbox");
        }
    }

    @Test
    void unauthenticatedRequestsAreAuditedWithoutATenant() throws Exception {
        assertThat(post("/v1/fixture/counters/delta", "Bearer not-a-token", null).statusCode()).isEqualTo(401);
        assertThat(post("/v1/fixture/counters/delta", null, null).statusCode()).isEqualTo(401);
        List<JsonNode> failures = events("authentication", "FAILURE");
        assertThat(failures).hasSizeGreaterThanOrEqualTo(1);
        assertThat(failures).allSatisfy(event -> {
            assertThat(event.get("tenant").isNull()).isTrue();
            assertThat(event.get("resource").asString()).isEqualTo("POST /v1/fixture/counters/delta");
        });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE tenant_id IS NULL").query(Long.class).single())
                .isEqualTo(failures.size());
    }

    @Test
    void accessDenialsAreAuditedForTheCallersTenant() throws Exception {
        assertThat(post("/v1/fixture/counters/epsilon", token("inventory.read"), null).statusCode()).isEqualTo(403);
        JsonNode denied = singleEvent("authorization", "DENIED");
        assertThat(denied.get("tenant").asString()).isEqualTo("tenant-a");
        assertThat(denied.get("authorizationDecision").asString()).isEqualTo("DENY");
        assertThat(counterRows("epsilon")).isZero();
    }

    @Test
    void relayPublishesEveryPendingEventToTheAuditExchange() throws Exception {
        post("/v1/fixture/counters/zeta", token("inventory.receive"), null);
        post("/v1/fixture/counters/zeta", null, null);
        List<String> ids = jdbc.sql("SELECT event_id FROM audit_outbox").query(String.class).list();
        assertThat(ids).hasSizeGreaterThanOrEqualTo(3);

        assertThat(relay.relayOnce()).isEqualTo(ids.size());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE published_at IS NULL").query(Long.class).single()).isZero();
        List<GetResponse> messages = consumeArchive(ids.size());
        List<String> consumed = new ArrayList<>();
        for (GetResponse message : messages) {
            String eventId = JSON.readTree(new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8))
                    .get("eventId").asString();
            consumed.add(eventId);
            // The broker message carries the event ID and is routed by tenant (ADR-0005).
            assertThat(message.getProps().getMessageId()).isEqualTo(eventId);
            assertThat(message.getEnvelope().getRoutingKey()).isIn("tenant-a", "unauthenticated");
            assertThat(message.getProps().getDeliveryMode()).isEqualTo(2);
        }
        assertThat(consumed).containsAll(ids);
    }

    @Test
    void aPublishTheBrokerRefusesFailsSoTheEventStaysInTheOutbox(@Autowired RabbitProperties rabbit) {
        // A real broker refusal, not a simulated one: the business vhost has no audit exchange, so the broker closes
        // the channel and the publish is not confirmed (ADR-0005 "Publishing").
        RabbitAuditEventPublisher wrongVhost = new RabbitAuditEventPublisher(
                address(rabbit, RollingstoneRabbitMq.BUSINESS_VHOST), AUDIENCE, Duration.ofSeconds(5));
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> wrongVhost.publish("tenant-a", UUID.randomUUID().toString(), "{}"))
                    .isInstanceOf(Exception.class);
        }
        finally {
            wrongVhost.destroy();
        }
    }

    @Test
    void relayFailureKeepsEventsTurnsHealthDownAndIncrementsTheMetric() throws Exception {
        Thread.sleep(2_100); // let any earlier write-failure window lapse
        post("/v1/fixture/counters/eta", token("inventory.receive"), null);
        double before = metric("rollingstone_audit_relay_failures_total");
        publisher.setFailing(true);

        assertThat(relay.relayOnce()).isZero();
        assertThat(metric("rollingstone_audit_relay_failures_total")).isEqualTo(before + 1);
        assertThat(health()).isEqualTo(503);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE published_at IS NULL").query(Long.class).single())
                .isGreaterThanOrEqualTo(2);

        publisher.setFailing(false);
        assertThat(relay.relayOnce()).isGreaterThanOrEqualTo(2);
        assertThat(health()).isEqualTo(200);
    }

    @Test
    void credentialsLoggedByMistakeAreRedactedBeforeReachingTheConsole() {
        // If redaction failed, LogLeakCheckExtension would fail this class after all tests.
        String leaked = token("inventory.read");
        LoggerFactory.getLogger(AuditIT.class).warn("Simulated careless log line: Authorization: Bearer {}", leaked);
        LoggerFactory.getLogger(AuditIT.class).warn("Simulated careless log line with a raw token {}", leaked);
    }

    private String token(String scope) {
        return "Bearer " + TENANT_A.token(AUDIENCE, scope, claims -> { });
    }

    private HttpResponse<String> post(String path, String authorization, String correlationId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (correlationId != null) {
            request.header("X-Correlation-ID", correlationId);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private int health() throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/health")).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private double metric(String name) throws Exception {
        String body = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/prometheus"))
                .build(), HttpResponse.BodyHandlers.ofString()).body();
        return body.lines().filter(line -> line.startsWith(name + " ") || line.startsWith(name + "{"))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1))).sum();
    }

    private long counterRows(String name) {
        return jdbc.sql("SELECT COUNT(*) FROM counter_event WHERE name = :name").param("name", name).query(Long.class).single();
    }

    private List<JsonNode> events(String type, String outcome) {
        return jdbc.sql("SELECT payload FROM audit_outbox WHERE event_type = :type ORDER BY id").param("type", type)
                .query(String.class).list().stream().map(JSON::readTree)
                .filter(event -> outcome.equals(event.get("outcome").asString())).toList();
    }

    private JsonNode singleEvent(String type, String outcome) {
        List<JsonNode> events = events(type, outcome);
        assertThat(events).as(type + "/" + outcome).hasSize(1);
        return events.get(0);
    }

    /** Reads the audit archive the way the audit service will (Phase 3b): as a consumer of the quorum queue. */
    private List<GetResponse> consumeArchive(int expected) throws Exception {
        List<GetResponse> messages = new ArrayList<>();
        try (Connection connection = RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.AUDIT_VHOST)
                .newConnection(); Channel channel = connection.createChannel()) {
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline) {
                GetResponse message = channel.basicGet("rollingstone.audit.archive", true);
                if (message != null) {
                    messages.add(message);
                }
                else if (messages.size() >= expected && messages.size() >= countPublished()) {
                    break;
                }
                else {
                    Thread.sleep(100);
                }
            }
        }
        return messages;
    }

    private static RabbitAuditEventPublisher.BrokerAddress address(RabbitProperties rabbit, String vhost) {
        return new RabbitAuditEventPublisher.BrokerAddress(rabbit.determineHost(), rabbit.determinePort(),
                rabbit.determineUsername(), rabbit.determinePassword(), vhost);
    }

    private long countPublished() {
        return jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE published_at IS NOT NULL").query(Long.class).single();
    }

}

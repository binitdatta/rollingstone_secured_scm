package com.rollingstone.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.policy.fixture.PolicyFixtureApplication;
import com.rollingstone.test.containers.AccessEvents;
import com.rollingstone.test.containers.AccessEvents.Grant;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.TestIssuer;

/**
 * The policy starter in a running service, fed by real access-context events over RabbitMQ (Phase 3a AC5, AC6):
 * <ul>
 * <li>no scope record: 404 and an empty list, whatever the roles;</li>
 * <li>a supervisor scoped to WH1 gets 404 for WH2 and lists show only WH1, in SQL, never another tenant's rows;</li>
 * <li>zone grants narrow lists; ALL is tenant-wide; a missing role is 403 even in scope;</li>
 * <li>a scope change and a disable take effect within the measured event lag; a disabled user's still-valid token is
 * refused (401) and the refusal is audited with the subject;</li>
 * <li>an older event never replaces a newer one; workloads are limited by their client scopes, not facilities;</li>
 * <li>maker-checker: the approver role, a different person, and never AI approving AI.</li>
 * </ul>
 * Every denial is audited with its reason and the policy version.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3, §6 AC5, AC6, AC12; ADR-0006; WMS §15; FEDRAMP §10, §11,
 * §18 "Execution"; DEV-02.
 */
@SpringBootTest(classes = { PolicyFixtureApplication.class, PolicyIT.AdminConsumerConnection.class },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
class PolicyIT {

    static final String SCHEMA = "rollingstone_policy_fixture";
    static final String CONSUMER = "policy-fixture";
    static final String QUEUE = "rollingstone.access.events." + CONSUMER;
    static final String DEAD_LETTERS = QUEUE + ".dead";
    static final String AUDIENCE = "rollingstone-policy-fixture";
    static final TestIssuer TENANT_A = new TestIssuer("tenant-a");
    static final TestIssuer TENANT_B = new TestIssuer("tenant-b");
    static final JsonMapper JSON = new JsonMapper();
    static final Duration MAX_LAG = Duration.ofSeconds(5);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        RollingstoneMySql.Credentials owner = RollingstoneMySql.provisionSchemaOwner(SCHEMA, "rs_policy_fixture");
        RollingstoneMySql.executeAsRoot("USE " + SCHEMA, "DROP TABLE IF EXISTS outbox", "DROP TABLE IF EXISTS inbox",
                "DROP TABLE IF EXISTS audit_outbox", "DROP TABLE IF EXISTS user_scope_projection",
                "DROP TABLE IF EXISTS fixture_location",
                ddl("/com/rollingstone/messaging/db/outbox.sql"), ddl("/com/rollingstone/messaging/db/inbox.sql"),
                ddl("/com/rollingstone/audit/db/audit_outbox.sql"),
                ddl("/com/rollingstone/policy/db/user_scope_projection.sql"),
                "CREATE TABLE fixture_location (tenant_id VARCHAR(64) NOT NULL, code VARCHAR(64) NOT NULL,"
                        + " warehouse_id VARCHAR(64) NOT NULL, zone VARCHAR(64) NULL, PRIMARY KEY (tenant_id, code))",
                "INSERT INTO fixture_location VALUES ('tenant-a', 'A-WH1-Z1', 'WH1', 'Z1'),"
                        + " ('tenant-a', 'A-WH1-Z2', 'WH1', 'Z2'), ('tenant-a', 'A-WH1-DOCK', 'WH1', NULL),"
                        + " ('tenant-a', 'A-WH2-Z1', 'WH2', 'Z1'), ('tenant-b', 'B-WH1-Z1', 'WH1', 'Z1')");
        declareConsumerQueue();
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl(SCHEMA));
        registry.add("spring.datasource.username", owner::username);
        registry.add("spring.datasource.password", owner::password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.virtual-host", () -> RollingstoneRabbitMq.BUSINESS_VHOST);
        registry.add("rollingstone.security.service-name", () -> AUDIENCE);
        registry.add("rollingstone.security.audience", () -> AUDIENCE);
        registry.add("rollingstone.security.policy-version", () -> "fixture-v1");
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", TENANT_A::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", TENANT_A::issuer);
        registry.add("rollingstone.security.trusted-issuers[1].tenant-key", TENANT_B::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[1].issuer-uri", TENANT_B::issuer);
        registry.add("rollingstone.audit.relay-enabled", () -> "false");
        registry.add("rollingstone.messaging.consumer.name", () -> CONSUMER);
        registry.add("management.server.port", () -> "0");
    }

    /** The consumer's connection. Real consumer queues and users arrive with each checking service (sections 5–7). */
    @TestConfiguration
    static class AdminConsumerConnection {

        @Bean
        CachingConnectionFactory connectionFactory() {
            CachingConnectionFactory factory = new CachingConnectionFactory(RollingstoneRabbitMq.host(),
                    RollingstoneRabbitMq.port());
            factory.setUsername(RollingstoneRabbitMq.ADMIN_USER);
            factory.setPassword(RollingstoneRabbitMq.password("RABBITMQ_ADMIN_PASSWORD"));
            factory.setVirtualHost(RollingstoneRabbitMq.BUSINESS_VHOST);
            return factory;
        }
    }

    @AfterAll
    static void stopIssuers() {
        TENANT_A.close();
        TENANT_B.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    javax.sql.DataSource dataSource;

    JdbcClient jdbc;
    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void withoutAScopeRecordNothingIsVisibleWhateverTheRoles() {
        String user = newSubject();
        String token = person(TENANT_A, user, "inventory-controller", "tenant-administrator", "network-director");
        assertThat(get("/v1/fixture/warehouses/WH1", token).statusCode()).isEqualTo(404);
        assertThat(list(token)).isEmpty();
        JsonNode denial = lastAudit(user, "warehouse.read");
        assertThat(denial.path("reason").asString()).isEqualTo(PolicyDecision.NO_SCOPE);
        assertThat(denial.path("authorizationDecision").asString()).isEqualTo("DENY");
        assertThat(denial.path("resource").asString()).isEqualTo("warehouse/WH1");
        assertThat(denial.path("policyVersion").asString()).isEqualTo("fixture-v1+" + RollingstonePolicy.VERSION);
    }

    @Test
    void aSupervisorScopedToWh1SeesOnlyWh1AndTheChangeArrivesWithinTheLag() {
        String user = newSubject();
        String token = person(TENANT_A, user, "inventory-controller");
        AccessEvents.scopeChanged("tenant-a", user, Grant.facility("WH1"));
        Duration lag = awaitStatus(() -> get("/v1/fixture/warehouses/WH1", token).statusCode(), 200);
        System.out.printf("Policy: scope change to effect %d ms%n", lag.toMillis());
        assertThat(lag).isLessThan(MAX_LAG);

        assertThat(get("/v1/fixture/warehouses/WH2", token).statusCode()).as("out of scope looks missing").isEqualTo(404);
        assertThat(lastAudit(user, "warehouse.read").path("reason").asString()).isEqualTo(PolicyDecision.OUT_OF_SCOPE);
        assertThat(list(token)).as("filtered in SQL, tenant-b's WH1 excluded")
                .containsExactly("A-WH1-DOCK", "A-WH1-Z1", "A-WH1-Z2");
        assertThat(get("/v1/fixture/warehouses/WH1", person(TENANT_A, user)).statusCode())
                .as("in scope but without the role").isEqualTo(403);

        // The same subject in another tenant has no scope there: a grant never crosses tenants.
        assertThat(get("/v1/fixture/warehouses/WH1", person(TENANT_B, user, "inventory-controller")).statusCode())
                .isEqualTo(404);
    }

    @Test
    void zoneAndTenantWideGrants() {
        String zoned = newSubject();
        AccessEvents.scopeChanged("tenant-a", zoned, new Grant("WH1", "Z1", null));
        String zonedToken = person(TENANT_A, zoned, "inventory-controller");
        awaitStatus(() -> get("/v1/fixture/warehouses/WH1", zonedToken).statusCode(), 200);
        assertThat(list(zonedToken)).containsExactly("A-WH1-DOCK", "A-WH1-Z1");

        String director = newSubject();
        AccessEvents.scopeChanged("tenant-a", director, Grant.facility("ALL"));
        String directorToken = person(TENANT_A, director, "inventory-controller");
        awaitStatus(() -> get("/v1/fixture/warehouses/WH2", directorToken).statusCode(), 200);
        assertThat(list(directorToken)).containsExactly("A-WH1-DOCK", "A-WH1-Z1", "A-WH1-Z2", "A-WH2-Z1");
    }

    @Test
    void aDisabledUserIsRefusedOnTheNextRequestAndOlderEventsNeverWin() {
        String user = newSubject();
        String token = person(TENANT_A, user, "inventory-controller");
        AccessEvents.publish("UserScopeChanged", "tenant-a", user, "ACTIVE", List.of(Grant.facility("WH1")), 10);
        awaitStatus(() -> get("/v1/fixture/warehouses/WH1", token).statusCode(), 200);

        AccessEvents.publish("UserDisabled", "tenant-a", user, "DISABLED", List.of(Grant.facility("WH1")), 11);
        Duration lag = awaitStatus(() -> get("/v1/fixture/warehouses/WH1", token).statusCode(), 401);
        System.out.printf("Policy: disable to refused token %d ms%n", lag.toMillis());
        assertThat(lag).isLessThan(MAX_LAG);
        JsonNode refusal = lastAudit(user, "authenticate");
        assertThat(refusal.path("reason").asString()).isEqualTo(PolicyDecision.USER_DISABLED);
        assertThat(refusal.path("outcome").asString()).isEqualTo("DENIED");

        // A late, older "active" event changes nothing.
        AccessEvents.publish("UserScopeChanged", "tenant-a", user, "ACTIVE", List.of(Grant.facility("WH1")), 9);
        AccessEvents.publish("UserScopeChanged", "tenant-a", newSubject(), "ACTIVE", List.of(), 1); // a marker after it
        pause(Duration.ofMillis(500));
        assertThat(get("/v1/fixture/warehouses/WH1", token).statusCode()).isEqualTo(401);
        assertThat(jdbc().sql("SELECT aggregate_version FROM user_scope_projection WHERE tenant_id = 'tenant-a'"
                + " AND aggregate_id = ?").param(user).query(Long.class).single()).isEqualTo(11L);
    }

    @Test
    void workloadsAreLimitedByTheirClientScopesNotByFacilities() {
        String workload = TENANT_A.token(AUDIENCE, "inventory.read", claims -> { });
        assertThat(get("/v1/fixture/stock/WH2", workload).statusCode()).isEqualTo(200);
        assertThat(get("/v1/fixture/stock/WH2", TENANT_A.token(AUDIENCE, "inventory.receive", claims -> { }))
                .statusCode()).as("without the client scope").isEqualTo(403);
    }

    @Test
    void makerChecker() {
        String maker = newSubject();
        String checker = newSubject();
        assertThat(approve(person(TENANT_A, checker, "master-data-approver"), maker, "HUMAN")).isEqualTo(200);
        assertThat(approve(person(TENANT_A, checker, "master-data-maintainer"), maker, "HUMAN"))
                .as("without the approver role").isEqualTo(403);
        assertThat(approve(person(TENANT_A, maker, "master-data-approver", "master-data-maintainer"), maker, "HUMAN"))
                .as("own change, even holding both roles").isEqualTo(403);
        String agent = TENANT_A.token(AUDIENCE, "openid", claims -> claims.subject(newSubject())
                .claim("actor_type", "ai").claim("realm_access", Map.of("roles", List.of("master-data-approver"))));
        assertThat(approve(agent, maker, "AI")).as("AI never approves AI").isEqualTo(403);
        assertThat(approve(agent, maker, "HUMAN")).isEqualTo(200);
    }

    private int approve(String token, String proposer, String actorType) {
        return send(HttpRequest.newBuilder(uri("/v1/fixture/approvals?proposer=" + proposer + "&proposerActorType="
                + actorType)).POST(HttpRequest.BodyPublishers.noBody()), token).statusCode();
    }

    private List<String> list(String token) {
        HttpResponse<String> response = get("/v1/fixture/locations", token);
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body()).valueStream().map(JsonNode::asString).toList();
    }

    private JsonNode lastAudit(String subject, String action) {
        return JSON.readTree(jdbc().sql("SELECT payload FROM audit_outbox WHERE payload->>'$.subject' = ?"
                + " AND payload->>'$.action' = ? ORDER BY id DESC LIMIT 1").param(subject).param(action)
                .query(String.class).single());
    }

    private static Duration awaitStatus(IntSupplier status, int expected) {
        long started = System.nanoTime();
        while (status.getAsInt() != expected) {
            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            assertThat(waited).as("waiting for HTTP " + expected).isLessThan(Duration.ofSeconds(15));
            pause(Duration.ofMillis(20));
        }
        return Duration.ofNanos(System.nanoTime() - started);
    }

    private static String person(TestIssuer issuer, String subject, String... roles) {
        return issuer.token(AUDIENCE, "openid", claims -> claims.subject(subject).claim("actor_type", "human")
                .claim("azp", "rollingstone-web").claim("realm_access", Map.of("roles", List.of(roles))));
    }

    private HttpResponse<String> get(String path, String token) {
        return send(HttpRequest.newBuilder(uri(path)).GET(), token);
    }

    private HttpResponse<String> send(HttpRequest.Builder request, String token) {
        try {
            return http.send(request.header("Authorization", "Bearer " + token).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private JdbcClient jdbc() {
        if (jdbc == null) {
            jdbc = JdbcClient.create(dataSource);
        }
        return jdbc;
    }

    private static String newSubject() {
        return UUID.randomUUID().toString();
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private static String ddl(String resource) throws IOException {
        try (InputStream in = PolicyIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> !line.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b).trim()
                    .replaceAll(";\\s*$", "");
        }
    }

    /** A consumer queue shaped as ADR-0005 §3 requires, bound to the access exchange. */
    private static void declareConsumerQueue() throws Exception {
        try (Connection connection = RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.BUSINESS_VHOST)
                .newConnection(); Channel channel = connection.createChannel()) {
            channel.exchangeDeclare(DEAD_LETTERS, "fanout", true);
            channel.queueDeclare(DEAD_LETTERS, true, false, false, Map.of("x-queue-type", "quorum"));
            channel.queueBind(DEAD_LETTERS, DEAD_LETTERS, "");
            channel.queueDeclare(QUEUE, true, false, false, Map.of("x-queue-type", "quorum",
                    "x-single-active-consumer", true, "x-delivery-limit", 2, "x-overflow", "reject-publish",
                    "x-dead-letter-exchange", DEAD_LETTERS, "x-dead-letter-strategy", "at-least-once"));
            channel.queueBind(QUEUE, AccessEvents.EXCHANGE, "#");
        }
    }
}

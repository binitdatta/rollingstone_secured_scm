package com.rollingstone.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.messaging.fixture.FixtureHandler;
import com.rollingstone.messaging.fixture.FixtureWriter;
import com.rollingstone.messaging.fixture.MessagingFixtureApplication;
import com.rollingstone.messaging.inbox.InboxStore;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.messaging.outbox.OutboxRelay;
import com.rollingstone.messaging.outbox.OutboxStore;
import com.rollingstone.messaging.projection.FullStateProjection;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.crosstenant.CrossTenantCoverage;
import com.rollingstone.test.crosstenant.CrossTenantTest;
import com.rollingstone.test.logscan.LogLeakCheckExtension;
import com.rollingstone.test.tokens.TestIssuer;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantPartition;

/**
 * The messaging starter end to end, against MySQL 8.4 (TLS) and RabbitMQ with the real topology (ADR-0005):
 * <ul>
 * <li>events are written only inside a business transaction and relayed with publisher confirms, carrying the
 * publisher's verified {@code user_id};</li>
 * <li>a consumer applies each event once (inbox), and a projection never moves to an older aggregate version;</li>
 * <li>events with an unknown tenant, a tenant that does not match the routing key, or a publisher other than the
 * owning service are refused before any work, dead-lettered, and audited (FEDRAMP §8 "Messaging");</li>
 * <li>a handler that keeps failing is retried up to the queue's delivery limit, then dead-lettered.</li>
 * </ul>
 * The publisher is the least-privilege {@code rollingstone-inventory-service} user. Real consumer queues and users
 * arrive with their services (Phase 3a sections 3–7); here the test declares a consumer queue shaped as ADR-0005 §3
 * requires, and the consumer connects as the broker administrator.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1, AC11; WMS §17 "Reliability"; FEDRAMP §8 "Messaging",
 * §10; ADR-0005 §3, §4.
 */
@SpringBootTest(classes = { MessagingFixtureApplication.class, MessagingIT.AdminConsumerConnection.class },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
class MessagingIT {

    static final String SCHEMA = "rollingstone_messaging_fixture";
    static final String CONSUMER = "messaging-fixture";
    static final String QUEUE = "rollingstone.inventory.events." + CONSUMER;
    static final String DEAD_LETTERS = QUEUE + ".dead";
    static final TestIssuer TENANT_A = new TestIssuer("tenant-a");
    static final TenantKey A = TenantKey.of("tenant-a");
    static final TenantKey B = TenantKey.of("tenant-b");
    static final JsonMapper JSON = new JsonMapper();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        RollingstoneMySql.Credentials owner = RollingstoneMySql.provisionSchemaOwner(SCHEMA, "rs_messaging_fixture");
        RollingstoneMySql.executeAsRoot("USE " + SCHEMA, "DROP TABLE IF EXISTS outbox", "DROP TABLE IF EXISTS inbox",
                "DROP TABLE IF EXISTS audit_outbox", "DROP TABLE IF EXISTS fixture_projection",
                ddl("/com/rollingstone/messaging/db/outbox.sql"), ddl("/com/rollingstone/messaging/db/inbox.sql"),
                ddl("/com/rollingstone/audit/db/audit_outbox.sql"),
                "CREATE TABLE fixture_projection (tenant_id VARCHAR(64) NOT NULL, aggregate_id CHAR(36) NOT NULL,"
                        + " aggregate_version BIGINT NOT NULL, name VARCHAR(64) NOT NULL,"
                        + " PRIMARY KEY (tenant_id, aggregate_id))");
        declareConsumerQueue();
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl(SCHEMA));
        registry.add("spring.datasource.username", owner::username);
        registry.add("spring.datasource.password", owner::password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-inventory-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_INVENTORY_PASSWORD"));
        registry.add("spring.rabbitmq.virtual-host", () -> RollingstoneRabbitMq.BUSINESS_VHOST);
        registry.add("rollingstone.security.service-name", () -> "rollingstone-messaging-fixture");
        registry.add("rollingstone.security.audience", () -> "rollingstone-messaging-fixture");
        registry.add("rollingstone.security.trusted-issuers[0].tenant-key", TENANT_A::tenantKey);
        registry.add("rollingstone.security.trusted-issuers[0].issuer-uri", TENANT_A::issuer);
        registry.add("rollingstone.audit.relay-enabled", () -> "false");
        registry.add("rollingstone.messaging.context", () -> "inventory");
        registry.add("rollingstone.messaging.outbox.relay-enabled", () -> "false");
        registry.add("rollingstone.messaging.consumer.name", () -> CONSUMER);
        registry.add("management.server.port", () -> "0");
    }

    /** The consumer's connection. Production consumers connect as their own service user (ADR-0005 §5). */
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
    static void stopIssuer() {
        TENANT_A.close();
    }

    @Autowired
    FixtureWriter writer;

    @Autowired
    DomainEvents events;

    @Autowired
    OutboxRelay relay;

    @Autowired
    FixtureHandler handler;

    @Autowired
    InboxStore inbox;

    @Autowired
    FullStateProjection projection;

    @Autowired
    OutboxStore outboxStore;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext context;

    @Test
    void anEventCanOnlyBeWrittenInsideABusinessTransaction() {
        assertThatThrownBy(() -> events.append(A, FixtureHandler.CHANGED, "WH-1", "Fixture", id(), 1, null,
                Map.of("name", "x"))).isInstanceOf(IllegalStateException.class).hasMessageContaining("transaction");
    }

    @Test
    void aRelayedEventIsAppliedOnceEvenWhenDeliveredTwice() {
        String aggregate = id();
        EventEnvelope event = writer.write(A, FixtureHandler.CHANGED, aggregate, 1, "alpha");
        assertThat(relay.relayOnce()).isGreaterThanOrEqualTo(1);
        await(() -> inbox.contains(A, QUEUE, event.eventId()));
        assertThat(name(aggregate)).isEqualTo("alpha");

        // At-least-once: the relay crashed after sending but before marking the row published, and sends it again.
        jdbc.sql("UPDATE outbox SET published_at = NULL WHERE event_id = ?").param(event.eventId()).update();
        relay.relayOnce();
        EventEnvelope marker = writer.write(A, FixtureHandler.CHANGED, id(), 1, "marker");
        relay.relayOnce();
        await(() -> inbox.contains(A, QUEUE, marker.eventId())); // the queue is ordered: the duplicate came first
        assertThat(handler.calls(event.eventId())).isEqualTo(1);
    }

    @Test
    void aProjectionNeverMovesBackToAnOlderVersion() {
        String aggregate = id();
        writer.write(A, FixtureHandler.CHANGED, aggregate, 2, "newer");
        EventEnvelope older = writer.write(A, FixtureHandler.CHANGED, aggregate, 1, "older");
        relay.relayOnce();
        await(() -> inbox.contains(A, QUEUE, older.eventId()));
        assertThat(name(aggregate)).isEqualTo("newer");
        assertThat(projection.version(A, "fixture_projection", aggregate)).isEqualTo(2);
    }

    @Test
    void anEventForAnUnknownTenantIsRefusedDeadLetteredAndAudited() throws Exception {
        String eventId = publishAsInventory("tenant-z", "tenant-z.FixtureChanged", "tenant-z");
        assertDeadLetteredAndAudited(eventId, "unknown-tenant");
    }

    @Test
    void anEventWhoseTenantDoesNotMatchItsRoutingKeyIsRefused() throws Exception {
        String eventId = publishAsInventory("tenant-a", "tenant-q.FixtureChanged", "tenant-a");
        assertDeadLetteredAndAudited(eventId, "tenant-mismatch");
    }

    @Test
    void anEventNotPublishedByTheOwningServiceIsRefused() throws Exception {
        String eventId = UUID.randomUUID().toString();
        ConnectionFactory admin = RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.BUSINESS_VHOST);
        publish(admin, RollingstoneRabbitMq.ADMIN_USER, eventId, "tenant-a", "tenant-a.FixtureChanged", "tenant-a");
        assertDeadLetteredAndAudited(eventId, "publisher-mismatch");
    }

    @Test
    void aHandlerThatKeepsFailingIsRetriedThenDeadLettered() {
        EventEnvelope poison = writer.write(A, FixtureHandler.POISON, id(), 1, "poison");
        relay.relayOnce();
        String dead = awaitDeadLetter(poison.eventId());
        assertThat(dead).contains(poison.eventId());
        assertThat(handler.calls(poison.eventId())).isGreaterThan(1);
        assertThat(inbox.contains(A, QUEUE, poison.eventId())).isFalse();
    }

    @CrossTenantTest(sqlAccess = { "OutboxStore#append", "OutboxStore#appendAll", "OutboxStore#lockPending", "OutboxStore#markPublished",
            "OutboxStore#oldestPending", "OutboxStore#countPending" })
    void outboxRowsAreBoundToTheirTenant() {
        EventEnvelope event = writer.write(A, FixtureHandler.CHANGED, id(), 1, "tenant-a only");
        long id = jdbc.sql("SELECT id FROM outbox WHERE event_id = ?").param(event.eventId()).query(Long.class).single();
        TenantPartition b = TenantPartition.of(B);
        assertThat(outboxStore.lockPending(b, 1000)).noneMatch(row -> row.id() == id);
        assertThat(outboxStore.countPending(b)).isZero();
        assertThat(outboxStore.oldestPending(b)).isEmpty();
        outboxStore.markPublished(b, id, Instant.now());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbox WHERE id = ? AND published_at IS NULL").param(id)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(outboxStore.countPending(TenantPartition.of(A))).isPositive();
        // The batch path binds every row to the tenant too, and the relay publishes them like any other.
        List<EventEnvelope> batch = writer.writeAll(A, FixtureHandler.CHANGED, List.of(id(), id(), id()), "batch");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM outbox WHERE tenant_id = 'tenant-a' AND event_id IN (:ids)")
                .param("ids", batch.stream().map(EventEnvelope::eventId).toList()).query(Long.class).single())
                .isEqualTo(3);
        assertThat(outboxStore.lockPending(b, 1000)).noneMatch(row -> batch.stream()
                .anyMatch(written -> written.eventId().equals(row.eventId())));
        relay.relayOnce();
        await(() -> batch.stream().allMatch(written -> handler.calls(written.eventId()) > 0));
    }

    @CrossTenantTest(sqlAccess = { "InboxStore#recordFirstDelivery", "InboxStore#contains" })
    void inboxEntriesAreBoundToTheirTenant() {
        String eventId = id();
        assertThat(inbox.recordFirstDelivery(A, "cross-tenant-probe", eventId, "Probe", Instant.now())).isTrue();
        assertThat(inbox.contains(B, "cross-tenant-probe", eventId)).isFalse();
        assertThat(inbox.contains(A, "cross-tenant-probe", eventId)).isTrue();
    }

    @CrossTenantTest(sqlAccess = { "FullStateProjection#apply", "FullStateProjection#version" })
    void projectionRowsAreBoundToTheirTenant() {
        String aggregate = id();
        jdbcTransaction(() -> projection.apply(A, "fixture_projection", aggregate, 1, Map.of("name", "a")));
        assertThat(projection.version(B, "fixture_projection", aggregate)).isNull();
        jdbcTransaction(() -> projection.apply(B, "fixture_projection", aggregate, 5, Map.of("name", "b")));
        assertThat(name(aggregate)).isEqualTo("a");
        assertThat(projection.version(A, "fixture_projection", aggregate)).isEqualTo(1);
    }

    @Test
    void everyTenantScopedSqlMethodOfTheStarterHasACrossTenantTest() {
        CrossTenantCoverage.assertComplete(context, "com.rollingstone.messaging", "com.rollingstone.messaging");
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private void assertDeadLetteredAndAudited(String eventId, String reason) {
        awaitDeadLetter(eventId);
        assertThat(handler.calls(eventId)).isZero();
        await(() -> jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE ? AND payload LIKE ?")
                .params("%" + eventId + "%", "%" + reason + "%").query(Long.class).single() > 0);
        String audit = jdbc.sql("SELECT payload FROM audit_outbox WHERE payload LIKE ?").param("%" + eventId + "%")
                .query(String.class).single();
        var node = JSON.readTree(audit);
        assertThat(node.get("authorizationDecision").asString()).isEqualTo("DENY");
        assertThat(node.get("outcome").asString()).isEqualTo("DENIED");
        assertThat(node.get("tenant").isNull()).as("nothing in a refused message is trusted").isTrue();
    }

    private static String publishAsInventory(String headerTenant, String routingKey, String envelopeTenant)
            throws Exception {
        String eventId = UUID.randomUUID().toString();
        publish(RollingstoneRabbitMq.connectionFactory("rollingstone-inventory-service",
                RollingstoneRabbitMq.password("RABBITMQ_INVENTORY_PASSWORD"), RollingstoneRabbitMq.BUSINESS_VHOST),
                "rollingstone-inventory-service", eventId, headerTenant, routingKey, envelopeTenant);
        return eventId;
    }

    private static void publish(ConnectionFactory factory, String userId, String eventId, String headerTenant,
            String routingKey, String envelopeTenant) throws Exception {
        Map<String, Object> envelope = new HashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("eventType", FixtureHandler.CHANGED);
        envelope.put("schemaVersion", 1);
        envelope.put("tenant", envelopeTenant);
        envelope.put("aggregateType", "Fixture");
        envelope.put("aggregateId", UUID.randomUUID().toString());
        envelope.put("aggregateVersion", 1);
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("payload", Map.of("name", "forged"));
        try (Connection connection = factory.newConnection(); Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("rollingstone.inventory.events", routingKey, true,
                    new AMQP.BasicProperties.Builder().messageId(eventId).type(FixtureHandler.CHANGED).userId(userId)
                            .contentType("application/json").deliveryMode(2)
                            .headers(Map.of("tenant", headerTenant)).build(),
                    JSON.writeValueAsBytes(envelope));
            channel.waitForConfirmsOrDie(10_000);
        }
    }

    /** Waits until the dead-letter queue holds the event; returns its body. Other messages are put back. */
    private static String awaitDeadLetter(String eventId) {
        long deadline = System.currentTimeMillis() + 30_000;
        try (Connection connection = RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.BUSINESS_VHOST)
                .newConnection(); Channel channel = connection.createChannel()) {
            while (System.currentTimeMillis() < deadline) {
                GetResponse response = channel.basicGet(DEAD_LETTERS, false);
                if (response == null) {
                    Thread.sleep(200);
                    continue;
                }
                if (eventId.equals(response.getProps().getMessageId())) {
                    channel.basicAck(response.getEnvelope().getDeliveryTag(), false);
                    return new String(response.getBody(), StandardCharsets.UTF_8);
                }
                channel.basicAck(response.getEnvelope().getDeliveryTag(), false); // belongs to an earlier test
            }
        }
        catch (Exception ex) {
            throw new IllegalStateException("Cannot read " + DEAD_LETTERS, ex);
        }
        throw new AssertionError("Event " + eventId + " never reached " + DEAD_LETTERS);
    }

    /** A consumer queue shaped as ADR-0005 §3 requires, bound to the inventory exchange. */
    private static void declareConsumerQueue() throws Exception {
        try (Connection connection = RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.BUSINESS_VHOST)
                .newConnection(); Channel channel = connection.createChannel()) {
            channel.exchangeDeclare(DEAD_LETTERS, "fanout", true);
            channel.queueDeclare(DEAD_LETTERS, true, false, false, Map.of("x-queue-type", "quorum"));
            channel.queueBind(DEAD_LETTERS, DEAD_LETTERS, "");
            channel.queueDeclare(QUEUE, true, false, false, Map.of("x-queue-type", "quorum",
                    "x-single-active-consumer", true, "x-delivery-limit", 2, "x-overflow", "reject-publish",
                    "x-dead-letter-exchange", DEAD_LETTERS, "x-dead-letter-strategy", "at-least-once"));
            channel.queueBind(QUEUE, "rollingstone.inventory.events", "#");
        }
    }

    private void jdbcTransaction(Runnable work) {
        new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                        context.getBean(javax.sql.DataSource.class))).executeWithoutResult(status -> work.run());
    }

    private String name(String aggregate) {
        return jdbc.sql("SELECT name FROM fixture_projection WHERE tenant_id = 'tenant-a' AND aggregate_id = ?")
                .param(aggregate).query(String.class).single();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static String ddl(String resource) throws Exception {
        return new String(MessagingIT.class.getResourceAsStream(resource).readAllBytes(), StandardCharsets.UTF_8)
                .replaceAll("(?m)^--.*$", "");
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Condition not met within 30 seconds");
            }
            try {
                Thread.sleep(100);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError(ex);
            }
        }
    }
}

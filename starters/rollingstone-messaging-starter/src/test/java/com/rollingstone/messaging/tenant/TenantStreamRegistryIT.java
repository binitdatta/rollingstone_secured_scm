package com.rollingstone.messaging.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.rollingstone.messaging.fixture.MessagingFixtureApplication;
import com.rollingstone.security.token.TrustedIssuerRegistry;
import com.rollingstone.test.containers.RollingstoneMySql;
import com.rollingstone.test.containers.RollingstoneRabbitMq;
import com.rollingstone.test.containers.TenantEvents;
import com.rollingstone.test.logscan.LogLeakCheckExtension;

/**
 * The trusted-issuer allowlist read from the tenant stream (Phase 3a §2.2), against RabbitMQ with the real topology.
 * The service connects as its own least-privilege user ({@code rollingstone-inventory-service}), which may read the
 * tenant stream and nothing else.
 * <ul>
 * <li>At startup the stream is replayed from its first offset: tenants activated before the service started are
 * trusted as soon as it is up.</li>
 * <li>Activation and suspension take effect within the measured event lag.</li>
 * <li>An older version never overrides a newer one.</li>
 * <li>Events from another publisher, naming an issuer other than the tenant's own realm, or for a reserved key are
 * refused, change nothing, and are audited.</li>
 * </ul>
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1 (replay), §2.2, §6 AC2; DEV-03; FEDRAMP §8 "Messaging",
 * §10; ADR-0005.
 */
@SpringBootTest(classes = MessagingFixtureApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(LogLeakCheckExtension.class)
class TenantStreamRegistryIT {

    static final String SCHEMA = "rollingstone_tenant_registry_fixture";
    static final String KEYCLOAK = "http://keycloak.rollingstone.test:8080";
    static final String BEFORE_START = key("replayed");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        RollingstoneMySql.Credentials owner = RollingstoneMySql.provisionSchemaOwner(SCHEMA, "rs_registry_fixture");
        RollingstoneMySql.executeAsRoot("USE " + SCHEMA, "DROP TABLE IF EXISTS outbox", "DROP TABLE IF EXISTS inbox",
                "DROP TABLE IF EXISTS audit_outbox", ddl("/com/rollingstone/messaging/db/outbox.sql"),
                ddl("/com/rollingstone/messaging/db/inbox.sql"), ddl("/com/rollingstone/audit/db/audit_outbox.sql"));
        // Published before the service starts: it must be trusted once startup completes, by replay alone.
        TenantEvents.activated(KEYCLOAK, BEFORE_START);
        registry.add("spring.datasource.url", () -> RollingstoneMySql.jdbcUrl(SCHEMA));
        registry.add("spring.datasource.username", owner::username);
        registry.add("spring.datasource.password", owner::password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.rabbitmq.host", RollingstoneRabbitMq::host);
        registry.add("spring.rabbitmq.port", RollingstoneRabbitMq::port);
        registry.add("spring.rabbitmq.username", () -> "rollingstone-inventory-service");
        registry.add("spring.rabbitmq.password", () -> RollingstoneRabbitMq.password("RABBITMQ_INVENTORY_PASSWORD"));
        registry.add("spring.rabbitmq.virtual-host", () -> RollingstoneRabbitMq.BUSINESS_VHOST);
        registry.add("rollingstone.security.service-name", () -> "rollingstone-registry-fixture");
        registry.add("rollingstone.security.audience", () -> "rollingstone-registry-fixture");
        registry.add("rollingstone.security.keycloak-url", () -> KEYCLOAK);
        registry.add("rollingstone.messaging.tenant-registry.enabled", () -> "true");
        registry.add("rollingstone.messaging.consumer.enabled", () -> "false");
        registry.add("rollingstone.audit.relay-enabled", () -> "false");
        registry.add("management.server.port", () -> "0");
    }

    @Autowired
    TrustedIssuerRegistry registry;

    @Autowired
    TenantRegistryHealthIndicator health;

    @Autowired
    JdbcClient jdbc;

    @Test
    void theRegistryIsTheTenantStreamAndStartupReplaysItFromTheStart() {
        assertThat(registry).isInstanceOf(TenantStreamRegistry.class);
        assertThat(((TenantStreamRegistry) registry).isCaughtUp()).isTrue();
        assertThat(trusted(BEFORE_START)).as("trusted by replay, with no wait").isTrue();
        assertThat(registry.findByIssuer(TenantEvents.issuer(KEYCLOAK, BEFORE_START)).orElseThrow().jwksUri())
                .hasToString(TenantEvents.issuer(KEYCLOAK, BEFORE_START) + "/protocol/openid-connect/certs");
        assertThat(health.health(true).getStatus()).isEqualTo(Status.UP);
        assertThat(registry.findByIssuer(TenantEvents.issuer(KEYCLOAK, key("never-activated")))).isEmpty();
    }

    @Test
    void activationAndSuspensionTakeEffectWithinTheMeasuredLag() {
        String tenant = key("live");
        long started = System.nanoTime();
        TenantEvents.activated(KEYCLOAK, tenant);
        await(() -> trusted(tenant));
        Duration activation = Duration.ofNanos(System.nanoTime() - started);

        started = System.nanoTime();
        TenantEvents.suspended(KEYCLOAK, tenant);
        await(() -> !trusted(tenant));
        Duration suspension = Duration.ofNanos(System.nanoTime() - started);

        System.out.printf("Tenant registry lag: activation %d ms, suspension %d ms%n", activation.toMillis(),
                suspension.toMillis());
        assertThat(activation).isLessThan(Duration.ofSeconds(5));
        assertThat(suspension).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void anOlderVersionNeverOverridesANewerOne() {
        String tenant = key("ordered");
        TenantEvents.activated(KEYCLOAK, tenant);
        await(() -> trusted(tenant));
        TenantEvents.suspended(KEYCLOAK, tenant);
        await(() -> !trusted(tenant));
        TenantEvents.publish("TenantActivated", tenant, TenantEvents.issuer(KEYCLOAK, tenant),
                envelope -> envelope.put("aggregateVersion", 1L));
        String marker = key("marker");
        TenantEvents.activated(KEYCLOAK, marker);
        await(() -> trusted(marker));
        assertThat(trusted(tenant)).as("a stale activation is ignored").isFalse();
    }

    @Test
    void forgedPublisherForeignIssuerAndReservedKeyAreRefusedAndAudited() {
        String forged = key("forged");
        TenantEvents.publishAs(RollingstoneRabbitMq.adminConnectionFactory(RollingstoneRabbitMq.BUSINESS_VHOST),
                RollingstoneRabbitMq.ADMIN_USER, "TenantActivated", forged, TenantEvents.issuer(KEYCLOAK, forged),
                envelope -> { });
        String foreign = key("foreign");
        TenantEvents.publish("TenantActivated", foreign, TenantEvents.issuer("http://attacker.test", foreign),
                envelope -> { });
        TenantEvents.publish("TenantActivated", "platform", TenantEvents.issuer(KEYCLOAK, "platform"), envelope -> { });

        await(() -> refusals("publisher-mismatch") > 0 && refusals("unexpected-issuer") > 0
                && refusals("malformed-envelope") > 0);
        assertThat(trusted(forged)).isFalse();
        assertThat(trusted(foreign)).isFalse();
        assertThat(registry.findByIssuer(TenantEvents.issuer(KEYCLOAK, "platform"))).isEmpty();
        assertThat(registry.findByIssuer(TenantEvents.issuer("http://attacker.test", foreign))).isEmpty();
    }

    boolean trusted(String tenant) {
        return registry.findByIssuer(TenantEvents.issuer(KEYCLOAK, tenant)).isPresent();
    }

    long refusals(String reason) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_outbox WHERE payload LIKE :reason")
                .param("reason", "%" + reason + "%").query(Long.class).single();
    }

    static String key(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String ddl(String resource) throws Exception {
        return new String(TenantStreamRegistryIT.class.getResourceAsStream(resource).readAllBytes(),
                StandardCharsets.UTF_8).replaceAll("(?m)^--.*$", "");
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Condition not met within 15 seconds");
            }
            try {
                Thread.sleep(20);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError(ex);
            }
        }
    }
}

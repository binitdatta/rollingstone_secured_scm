package com.rollingstone.messaging.tenant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageListener;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.context.SmartLifecycle;

import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.messaging.inbox.InboundEnvelopes;
import com.rollingstone.messaging.inbox.RejectedEvent;
import com.rollingstone.messaging.inbox.RejectedEvent.Reason;
import com.rollingstone.security.token.TrustedIssuer;
import com.rollingstone.security.token.TrustedIssuerRegistry;

/**
 * The trusted-issuer allowlist, built from the tenant registry's events (DEV-03): {@code TenantActivated} adds a
 * tenant's issuer and {@code TenantSuspended} removes it.
 *
 * <p><b>Reading.</b> The service reads {@code rollingstone.tenant.events.stream} (unlimited retention, ADR-0005) from
 * its first offset at every start: replaying the stream is how the allowlist is rebuilt, so nothing is stored locally.
 * It stays subscribed, so later changes apply within the event lag, measured by
 * {@code rollingstone.tenant.registry.lag}. Startup waits until the stream has been read up to the offset it had when
 * the service started; until then the {@code tenantRegistry} health is DOWN. After a broker reconnect the stream is
 * read again from the start, which is harmless: older aggregate versions are ignored.
 *
 * <p><b>Fail closed.</b> An empty registry trusts nothing. Each event passes the {@link InboundEnvelopes} checks
 * (it came through the tenant exchange and was published by {@code rollingstone-tenant-service}, as the broker
 * verifies), and names exactly the issuer {@code <keycloak-url>/realms/rollingstone-<tenant>}. A tenant key reserved for
 * the platform is never trusted. A refused event changes nothing and is audited; if that audit write fails, the
 * refusal is logged as an error and counted in {@code rollingstone.tenant.registry.refusals.unrecorded}, for alerting
 * (FEDRAMP §10: audit failures raise an alert). A stream has no dead-letter queue, so the event stays in the stream.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1 (replay), §2.2; DEV-03; DEV-12 point 2; WMS §14
 * "Provisioning", §17; FEDRAMP §5 "Token validation", §8 "Messaging", §10; ADR-0005.
 */
public class TenantStreamRegistry implements TrustedIssuerRegistry, MessageListener, SmartLifecycle {

    public static final String SOURCE_CONTEXT = "tenant";
    public static final String STREAM = "rollingstone.tenant.events.stream";
    public static final String TENANT_ACTIVATED = "TenantActivated";
    public static final String TENANT_SUSPENDED = "TenantSuspended";
    public static final String AGGREGATE_TYPE = "Tenant";
    static final String OFFSET_HEADER = "x-stream-offset";

    private static final Logger log = LoggerFactory.getLogger(TenantStreamRegistry.class);

    /** One tenant's latest state. */
    record Entry(long version, TrustedIssuer issuer, boolean active) {
    }

    private final ConnectionFactory connections;
    private final String keycloakUrl;
    private final Supplier<AuditRecorder> audit;
    private final JsonMapper json;
    private final Clock clock;
    private final String serviceName;
    private final String policyVersion;
    private final Duration startupTimeout;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private volatile Map<String, TrustedIssuer> trustedByIssuer = Map.of();
    private final CountDownLatch caughtUp = new CountDownLatch(1);
    private final AtomicReference<Instant> lastChange = new AtomicReference<>();
    private volatile long lastOffsetAtStart = -1;
    private final Counter refused;
    private final Counter unrecordedRefusals;
    private final Timer lag;
    private volatile SimpleMessageListenerContainer container;

    public TenantStreamRegistry(ConnectionFactory connections, String keycloakUrl, Supplier<AuditRecorder> audit,
            JsonMapper json, Clock clock, MeterRegistry meters, String serviceName, String policyVersion,
            Duration startupTimeout) {
        if (keycloakUrl == null || keycloakUrl.isBlank()) {
            throw new IllegalStateException("rollingstone.security.keycloak-url is required by the tenant registry: "
                    + "a tenant's only issuer is <keycloak-url>/realms/rollingstone-<tenant> (DEV-03)");
        }
        this.connections = connections;
        this.keycloakUrl = keycloakUrl;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.serviceName = serviceName;
        this.policyVersion = policyVersion;
        this.startupTimeout = startupTimeout;
        this.refused = Counter.builder("rollingstone.tenant.registry.refused")
                .description("Tenant events refused by a check").register(meters);
        this.unrecordedRefusals = Counter.builder("rollingstone.tenant.registry.refusals.unrecorded")
                .description("Refused tenant events whose audit record could not be written (alert)").register(meters);
        this.lag = Timer.builder("rollingstone.tenant.registry.lag")
                .description("From a tenant event's occurrence to its effect on this service's allowlist")
                .register(meters);
        Gauge.builder("rollingstone.tenant.registry.trusted", this, registry -> registry.trustedByIssuer.size())
                .description("Tenants whose issuer this service trusts").register(meters);
    }

    @Override
    public Optional<TrustedIssuer> findByIssuer(String issuer) {
        return issuer == null ? Optional.empty() : Optional.ofNullable(trustedByIssuer.get(issuer));
    }

    @Override
    public Collection<TrustedIssuer> all() {
        return trustedByIssuer.values();
    }

    /** Whether the stream has been read up to the offset it had at startup. */
    public boolean isCaughtUp() {
        return caughtUp.getCount() == 0;
    }

    /** Waits until {@link #isCaughtUp()}. */
    public boolean awaitCaughtUp(Duration timeout) throws InterruptedException {
        return caughtUp.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    public boolean isConsuming() {
        SimpleMessageListenerContainer current = container;
        return current != null && current.isRunning() && current.getActiveConsumerCount() > 0;
    }

    public Optional<Instant> lastChange() {
        return Optional.ofNullable(lastChange.get());
    }

    @Override
    public void onMessage(Message message) {
        boolean live = isCaughtUp();
        try {
            apply(message, live);
        }
        catch (RuntimeException unexpected) {
            // Never thrown back to the container: a stream cannot redeliver one message, and the allowlist is unchanged.
            log.error("A tenant event could not be applied ({}); the allowlist is unchanged",
                    unexpected.getClass().getSimpleName());
        }
        finally {
            Object offset = message.getMessageProperties().getHeaders().get(OFFSET_HEADER);
            if (offset instanceof Number number && number.longValue() >= lastOffsetAtStart) {
                caughtUp.countDown();
            }
        }
    }

    private void apply(Message message, boolean live) {
        MessageProperties properties = message.getMessageProperties();
        EventEnvelope event;
        String issuer;
        try {
            event = InboundEnvelopes.verify(message, SOURCE_CONTEXT, json);
            if (!TENANT_ACTIVATED.equals(event.eventType()) && !TENANT_SUSPENDED.equals(event.eventType())) {
                return; // another tenant event: not about trust
            }
            if (!TrustedIssuer.isValidTenantKey(event.tenant()) || !AGGREGATE_TYPE.equals(event.aggregateType())
                    || !event.tenant().equals(event.aggregateId())
                    || !event.tenant().equals(text(event.payload(), "tenantKey"))) {
                throw new RejectedEvent(Reason.MALFORMED_ENVELOPE);
            }
            issuer = TrustedIssuer.tenantIssuer(keycloakUrl, event.tenant());
            if (!issuer.equals(text(event.payload(), "issuer"))) {
                throw new RejectedEvent(Reason.UNEXPECTED_ISSUER);
            }
        }
        catch (RejectedEvent refusal) {
            refuse(properties, refusal.reason());
            return;
        }
        boolean active = TENANT_ACTIVATED.equals(event.eventType());
        if (update(event.tenant(), event.aggregateVersion(), TrustedIssuer.keycloak(event.tenant(), issuer), active)) {
            lastChange.set(clock.instant());
            if (live && event.occurredAt() != null) {
                lag.record(Duration.between(event.occurredAt(), clock.instant()));
            }
            log.info("Tenant {} is {} (version {})", event.tenant(), active ? "trusted" : "no longer trusted",
                    event.aggregateVersion());
        }
    }

    /** Applies a newer version only; returns whether anything changed. */
    synchronized boolean update(String tenant, long version, TrustedIssuer issuer, boolean active) {
        Entry current = entries.get(tenant);
        if (current != null && current.version() >= version) {
            return false;
        }
        entries.put(tenant, new Entry(version, issuer, active));
        Map<String, TrustedIssuer> trusted = new LinkedHashMap<>();
        entries.values().stream().filter(Entry::active).forEach(entry -> trusted.put(entry.issuer().issuer(), entry.issuer()));
        trustedByIssuer = Map.copyOf(trusted);
        return true;
    }

    private void refuse(MessageProperties properties, Reason reason) {
        refused.increment();
        AuditRecorder recorder = audit.get();
        if (recorder == null || !recorder.recordIndependently(InboundEnvelopes.refusal(properties, reason, STREAM,
                clock.instant(), serviceName, policyVersion))) {
            unrecordedRefusals.increment();
            log.error("Refused a tenant event ({}) and could not audit the refusal", reason.code());
            return;
        }
        log.warn("Refused a tenant event ({}); the allowlist is unchanged", reason.code());
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload == null ? null : payload.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    @Override
    public void start() {
        long length = streamLength();
        lastOffsetAtStart = length - 1;
        if (length == 0) {
            caughtUp.countDown();
        }
        SimpleMessageListenerContainer listener = new SimpleMessageListenerContainer(connections);
        listener.setQueueNames(STREAM);
        listener.setConsumerArguments(Map.of(OFFSET_HEADER, "first"));
        listener.setPrefetchCount(100);
        listener.setConcurrentConsumers(1);
        listener.setAcknowledgeMode(AcknowledgeMode.AUTO);
        listener.setAutoDeclare(false);
        listener.setMissingQueuesFatal(true);
        listener.setBeanName("rollingstone-tenant-registry");
        listener.setMessageListener(this);
        listener.afterPropertiesSet();
        listener.start();
        container = listener;
        try {
            if (!awaitCaughtUp(startupTimeout)) {
                log.warn("The tenant stream was not read to its end within {}; health stays DOWN until it is",
                        startupTimeout);
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Messages in the stream when the service starts (offsets 0 .. length-1; unlimited retention). */
    private long streamLength() {
        try (Connection connection = connections.createConnection();
                Channel channel = connection.createChannel(false)) {
            return channel.queueDeclarePassive(STREAM).getMessageCount();
        }
        catch (Exception ex) {
            throw new IllegalStateException("The tenant registry cannot read " + STREAM
                    + "; without it this service trusts no tenant (DEV-03)", ex);
        }
    }

    @Override
    public void stop() {
        SimpleMessageListenerContainer current = container;
        if (current != null) {
            current.stop();
            current.destroy();
            container = null;
        }
    }

    @Override
    public boolean isRunning() {
        return container != null;
    }

    /** Starts before the web server and the event consumers, which rely on the allowlist. */
    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE - 4096;
    }

    /** For tests and the health indicator. */
    List<String> trustedTenants() {
        return trustedByIssuer.values().stream().map(TrustedIssuer::tenantKey).sorted().toList();
    }
}

package com.rollingstone.messaging;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.amqp.autoconfigure.RabbitProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.AuditAutoConfiguration;
import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.messaging.inbox.DomainEventConsumer;
import com.rollingstone.messaging.inbox.DomainEventHandler;
import com.rollingstone.messaging.inbox.DomainEventListeners;
import com.rollingstone.messaging.inbox.InboxStore;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.messaging.outbox.OutboxHealthIndicator;
import com.rollingstone.messaging.outbox.OutboxRelay;
import com.rollingstone.messaging.outbox.OutboxStore;
import com.rollingstone.messaging.projection.FullStateProjection;
import com.rollingstone.security.config.RollingstoneSecurityProperties;
import com.rollingstone.security.token.TrustedIssuerRegistry;

/**
 * Wires the outbox and relay (when {@code rollingstone.messaging.context} is set), and one consumer per source
 * context for the service's {@link DomainEventHandler} beans.
 *
 * <p>The outbox, inbox and projections use plain JDBC transactions on the service's data source: the relay and the
 * consumers have no request and no tenant context, so they must not open a Hibernate session (the tenant resolver
 * fails closed). Business code writes events through {@link DomainEvents} inside its own transaction.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1; WMS §17; FEDRAMP §8 "Messaging"; ADR-0005.
 */
@AutoConfiguration(after = AuditAutoConfiguration.class, afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration" })
@ConditionalOnBean(DataSource.class)
@EnableConfigurationProperties(MessagingProperties.class)
public class MessagingAutoConfiguration {

    @Bean
    OutboxStore rollingstoneOutboxStore(DataSource dataSource) {
        return new OutboxStore(dataSource);
    }

    @Bean
    DomainEvents rollingstoneDomainEvents(OutboxStore outbox, ObjectProvider<JsonMapper> json, Clock clock,
            MessagingProperties properties) {
        return new DomainEvents(outbox, json.getIfAvailable(JsonMapper::new), clock,
                properties.getContext() == null ? null : MessagingNames.valid(properties.getContext()));
    }

    @Bean
    @ConditionalOnProperty("rollingstone.messaging.context")
    OutboxRelay rollingstoneOutboxRelay(DataSource dataSource, RabbitProperties rabbit, TrustedIssuerRegistry tenants,
            ObjectProvider<MeterRegistry> meters, Clock clock, MessagingProperties properties,
            RollingstoneSecurityProperties security) {
        MessagingProperties.Outbox outbox = properties.getOutbox();
        OutboxRelay relay = new OutboxRelay(new OutboxStore(dataSource), new DataSourceTransactionManager(dataSource),
                new OutboxRelay.BrokerAddress(rabbit.determineHost(), rabbit.determinePort(), rabbit.determineUsername(),
                        rabbit.determinePassword(), rabbit.determineVirtualHost()),
                tenants, meters.getIfAvailable(SimpleMeterRegistry::new), clock, properties.getContext(),
                security.getServiceName(), outbox.getRelayInterval(), outbox.getPublishTimeout(), outbox.getBatchSize());
        relay.setEnabled(outbox.isRelayEnabled());
        return relay;
    }

    @Bean
    @ConditionalOnBean(OutboxRelay.class)
    OutboxHealthIndicator domainEventsHealthIndicator(OutboxRelay relay, MessagingProperties properties) {
        return new OutboxHealthIndicator(relay, properties.getOutbox().getMaxBacklogAge());
    }

    @Bean
    InboxStore rollingstoneInboxStore(DataSource dataSource) {
        return new InboxStore(dataSource);
    }

    @Bean
    FullStateProjection rollingstoneFullStateProjection(DataSource dataSource) {
        return new FullStateProjection(dataSource);
    }

    @Bean
    @ConditionalOnBean(DomainEventHandler.class)
    @ConditionalOnProperty(value = "rollingstone.messaging.consumer.enabled", matchIfMissing = true)
    DomainEventListeners rollingstoneDomainEventListeners(List<DomainEventHandler> handlers, ConnectionFactory connections,
            InboxStore inbox, DataSource dataSource, TrustedIssuerRegistry tenants, AuditRecorder audit,
            ObjectProvider<JsonMapper> json, Clock clock, ObjectProvider<MeterRegistry> meters,
            MessagingProperties properties, RollingstoneSecurityProperties security) {
        String consumerName = properties.getConsumer().getName();
        if (consumerName == null) {
            throw new IllegalStateException("rollingstone.messaging.consumer.name is required: this service has "
                    + "event handlers, and its queues are named rollingstone.<source>.events.<consumer> (ADR-0005)");
        }
        MessagingNames.valid(consumerName);
        Map<String, Map<String, List<DomainEventHandler>>> bySource = new LinkedHashMap<>();
        for (DomainEventHandler handler : handlers) {
            Map<String, List<DomainEventHandler>> byType = bySource.computeIfAbsent(
                    MessagingNames.valid(handler.sourceContext()), source -> new LinkedHashMap<>());
            handler.eventTypes().forEach(type -> byType.computeIfAbsent(type, t -> new ArrayList<>()).add(handler));
        }
        DataSourceTransactionManager jdbcTransactions = new DataSourceTransactionManager(dataSource);
        List<DomainEventConsumer> consumers = new ArrayList<>();
        bySource.forEach((source, byType) -> consumers.add(new DomainEventConsumer(source, consumerName, byType, inbox,
                jdbcTransactions, tenants, audit, json.getIfAvailable(JsonMapper::new), clock,
                meters.getIfAvailable(SimpleMeterRegistry::new), security.getServiceName(), security.getPolicyVersion())));
        return new DomainEventListeners(connections, consumers, properties.getConsumer().getPrefetch());
    }
}

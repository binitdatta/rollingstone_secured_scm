package com.rollingstone.audit;

import java.time.Clock;

import javax.sql.DataSource;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.amqp.autoconfigure.RabbitProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.relay.AuditEventPublisher;
import com.rollingstone.audit.relay.AuditHealthIndicator;
import com.rollingstone.audit.relay.AuditOutboxRelay;
import com.rollingstone.audit.relay.AuditOutboxStore;
import com.rollingstone.audit.relay.RabbitAuditEventPublisher;
import com.rollingstone.security.config.RollingstoneSecurityProperties;
import com.rollingstone.security.token.TrustedIssuerRegistry;

/**
 * Wires the audit outbox, the {@link Audited} aspect, the security outcome listener, the relay and its health
 * indicator. A service with a data source always gets all of them; there is no switch that turns audit off.
 *
 * <p>Implements: FEDRAMP §10; WMS §15 "Audit"; docs/plan/PHASE-2-FOUNDATION.md §2.4.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration",
        "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
        "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration" },
        after = DataSourceTransactionManagerAutoConfiguration.class)
@ConditionalOnBean(DataSource.class)
@EnableAspectJAutoProxy
@EnableConfigurationProperties(AuditProperties.class)
public class AuditAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock rollingstoneAuditClock() {
        return Clock.systemUTC();
    }

    @Bean
    AuditEventFactory auditEventFactory(RollingstoneSecurityProperties security, Clock clock) {
        return new AuditEventFactory(security, clock);
    }

    @Bean
    AuditOutboxWriter auditOutboxWriter(DataSource dataSource, org.springframework.beans.factory.ObjectProvider<JsonMapper> json) {
        return new AuditOutboxWriter(dataSource, json.getIfAvailable(JsonMapper::new));
    }

    /**
     * Independent audit writes (401, 403, failed operations) and the relay have no tenant context, so they must not
     * open a Hibernate session (the tenant resolver fails closed). They use plain JDBC transactions on the same data
     * source. Not a bean, so it never becomes the application's transaction manager.
     */
    static DataSourceTransactionManager jdbcTransactions(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean
    AuditRecorder auditRecorder(AuditOutboxWriter writer, DataSource dataSource,
            org.springframework.beans.factory.ObjectProvider<PlatformTransactionManager> transactionManager,
            org.springframework.beans.factory.ObjectProvider<MeterRegistry> meters) {
        return new AuditRecorder(writer, jdbcTransactions(dataSource), transactionManager.getIfUnique(),
                meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    AuditedAspect auditedAspect(AuditRecorder recorder, AuditEventFactory events,
            PlatformTransactionManager transactionManager) {
        return new AuditedAspect(recorder, events, transactionManager);
    }

    @Bean
    SecurityAuditListener securityAuditListener(AuditRecorder recorder, AuditEventFactory events) {
        return new SecurityAuditListener(recorder, events);
    }

    @Bean
    @ConditionalOnMissingBean
    AuditEventPublisher rabbitAuditEventPublisher(RabbitProperties rabbit, AuditProperties properties,
            RollingstoneSecurityProperties security) {
        // Same broker and credentials as the service's business events, but the audit-only virtual host (ADR-0005).
        return new RabbitAuditEventPublisher(new RabbitAuditEventPublisher.BrokerAddress(rabbit.determineHost(),
                rabbit.determinePort(), rabbit.determineUsername(), rabbit.determinePassword(), properties.getVirtualHost()),
                security.getServiceName(), properties.getPublishTimeout());
    }

    @Bean
    AuditOutboxRelay auditOutboxRelay(DataSource dataSource, AuditEventPublisher publisher, TrustedIssuerRegistry tenants,
            org.springframework.beans.factory.ObjectProvider<MeterRegistry> meters, Clock clock,
            AuditProperties properties) {
        AuditOutboxRelay relay = new AuditOutboxRelay(new AuditOutboxStore(dataSource), jdbcTransactions(dataSource), publisher, tenants,
                meters.getIfAvailable(SimpleMeterRegistry::new), clock, properties.getRelayInterval(),
                properties.getRelayBatchSize());
        relay.setEnabled(properties.isRelayEnabled());
        return relay;
    }

    @Bean
    AuditHealthIndicator auditHealthIndicator(AuditOutboxRelay relay, AuditRecorder recorder, AuditProperties properties) {
        return new AuditHealthIndicator(relay, recorder::lastWriteFailure, properties.getMaxBacklogAge(),
                properties.getWriteFailureWindow());
    }
}

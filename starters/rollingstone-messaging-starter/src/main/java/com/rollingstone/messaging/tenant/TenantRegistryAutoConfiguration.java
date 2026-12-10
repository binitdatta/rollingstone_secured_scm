package com.rollingstone.messaging.tenant;

import java.time.Clock;

import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.messaging.MessagingProperties;
import com.rollingstone.security.config.RollingstoneSecurityAutoConfiguration;
import com.rollingstone.security.config.RollingstoneSecurityProperties;

/**
 * With {@code rollingstone.messaging.tenant-registry.enabled=true}, the trusted-issuer allowlist is read from the
 * tenant stream ({@link TenantStreamRegistry}) instead of configuration. Runs before the security auto-configuration,
 * whose configuration-based registry then backs off. Both at once is refused: a static entry would outlive a
 * suspension.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2; DEV-03.
 */
@AutoConfiguration(before = RollingstoneSecurityAutoConfiguration.class, afterName = {
        "org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration" })
@ConditionalOnProperty("rollingstone.messaging.tenant-registry.enabled")
@EnableConfigurationProperties({ MessagingProperties.class, RollingstoneSecurityProperties.class })
public class TenantRegistryAutoConfiguration {

    @Bean
    TenantStreamRegistry tenantStreamRegistry(ConnectionFactory connections, ObjectProvider<AuditRecorder> audit,
            ObjectProvider<JsonMapper> json, ObjectProvider<Clock> clock, ObjectProvider<MeterRegistry> meters,
            MessagingProperties properties, RollingstoneSecurityProperties security) {
        if (!security.getTrustedIssuers().isEmpty()) {
            throw new IllegalStateException("rollingstone.security.trusted-issuers must be empty when the allowlist "
                    + "comes from the tenant registry (rollingstone.messaging.tenant-registry.enabled)");
        }
        return new TenantStreamRegistry(connections, security.getKeycloakUrl(), audit::getIfAvailable,
                json.getIfAvailable(JsonMapper::new), clock.getIfAvailable(Clock::systemUTC),
                meters.getIfAvailable(SimpleMeterRegistry::new), security.getServiceName(), security.getPolicyVersion(),
                properties.getTenantRegistry().getStartupTimeout());
    }

    @Bean
    TenantRegistryHealthIndicator tenantRegistryHealthIndicator(TenantStreamRegistry registry) {
        return new TenantRegistryHealthIndicator(registry);
    }
}

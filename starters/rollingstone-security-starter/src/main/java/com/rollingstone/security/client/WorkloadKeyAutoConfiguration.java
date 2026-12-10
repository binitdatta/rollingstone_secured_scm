package com.rollingstone.security.client;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import com.rollingstone.security.config.RollingstoneSecurityProperties;

/**
 * Loads the service's workload key once, when {@code rollingstone.security.client.signing-key-location} is set, and
 * publishes its public half at {@code /actuator/jwks} (expose it with
 * {@code management.endpoints.web.exposure.include}). Services that call no other service have no key and no endpoint.
 *
 * <p>Implements: DEV-04, DEV-12; FEDRAMP §9; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 (D7).
 */
@AutoConfiguration(before = PrivateKeyJwtClientAutoConfiguration.class)
@ConditionalOnProperty(prefix = "rollingstone.security.client", name = "signing-key-location")
@EnableConfigurationProperties(RollingstoneSecurityProperties.class)
public class WorkloadKeyAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    WorkloadSigningKey workloadSigningKey(RollingstoneSecurityProperties properties) {
        RollingstoneSecurityProperties.Client client = properties.getClient();
        return new WorkloadSigningKey(PrivateKeyJwtKeys.load(client.getSigningKeyLocation(), client.getKeyId()));
    }

    @Bean
    @ConditionalOnMissingBean
    WorkloadJwksEndpoint workloadJwksEndpoint(WorkloadSigningKey signingKey) {
        return new WorkloadJwksEndpoint(signingKey);
    }
}

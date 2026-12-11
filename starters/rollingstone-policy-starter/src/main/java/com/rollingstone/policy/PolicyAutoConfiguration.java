package com.rollingstone.policy;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.AuditAutoConfiguration;
import com.rollingstone.audit.AuditEventFactory;
import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.messaging.MessagingAutoConfiguration;
import com.rollingstone.policy.projection.UserScopeProjection;
import com.rollingstone.policy.projection.UserScopeProjectionHandler;
import com.rollingstone.security.config.RollingstoneSecurityProperties;

/**
 * Wires the evaluator and the {@code @policy} bean. Unless the service supplies its own {@link UserScopeSource} (only
 * the access service does, from its authoritative tables), scopes come from the service's
 * {@code user_scope_projection}, kept current by a consumer of the access context's events; the service then needs
 * {@code rollingstone.messaging.consumer.name} and its queue {@code rollingstone.access.events.<consumer>} in the
 * broker topology (ADR-0005 §3).
 *
 * <p>The rule-set version is appended to the service's policy version, so every audit event names both
 * (ADR-0006 §6).
 *
 * <p>Implements: ADR-0006; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3.
 */
// Before messaging: its consumer is created only if a DomainEventHandler bean exists, such as the projection handler.
@AutoConfiguration(after = AuditAutoConfiguration.class, before = MessagingAutoConfiguration.class, afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration" })
@ConditionalOnBean(DataSource.class)
public class PolicyAutoConfiguration {

    /** Appends the rule-set version to {@code rollingstone.security.policy-version} (ADR-0006 §6). */
    @Bean
    static BeanPostProcessor rollingstonePolicyVersion() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof RollingstoneSecurityProperties properties) {
                    String version = properties.getPolicyVersion();
                    if (version == null || version.isBlank()) {
                        properties.setPolicyVersion(RollingstonePolicy.VERSION);
                    }
                    else if (!version.endsWith("+" + RollingstonePolicy.VERSION)) {
                        properties.setPolicyVersion(version + "+" + RollingstonePolicy.VERSION);
                    }
                }
                return bean;
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(UserScopeSource.class)
    UserScopeProjection rollingstoneUserScopeProjection(DataSource dataSource, ObjectProvider<JsonMapper> json) {
        return new UserScopeProjection(dataSource, json.getIfAvailable(JsonMapper::new));
    }

    @Bean
    @ConditionalOnBean(UserScopeProjection.class)
    UserScopeProjectionHandler rollingstoneUserScopeProjectionHandler(UserScopeProjection projection) {
        return new UserScopeProjectionHandler(projection);
    }

    @Bean
    @ConditionalOnMissingBean
    RollingstonePolicy rollingstonePolicy(UserScopeSource scopes) {
        return new ScopePolicy(scopes);
    }

    @Bean("policy")
    @ConditionalOnMissingBean
    PolicyChecks policy(RollingstonePolicy policy, UserScopeSource scopes, AuditRecorder audit,
            AuditEventFactory auditEvents) {
        return new PolicyChecks(policy, scopes, audit, auditEvents);
    }

    @Bean
    DisabledUserGate rollingstoneDisabledUserGate(UserScopeSource scopes) {
        return new DisabledUserGate(scopes);
    }
}

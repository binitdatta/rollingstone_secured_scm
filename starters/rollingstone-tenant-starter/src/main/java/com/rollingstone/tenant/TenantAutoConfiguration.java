package com.rollingstone.tenant;

import org.hibernate.cfg.MultiTenancySettings;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires tenant isolation: Hibernate's tenant resolver (always on, no opt-out), the {@code tenantGuard} bean and the MDC
 * filter.
 *
 * <p>Implements: DEV-02 controls 1, 2, 6; docs/plan/PHASE-2-FOUNDATION.md §2.2.
 */
@AutoConfiguration
public class TenantAutoConfiguration {

    @Bean
    TenantGuard tenantGuard() {
        return new TenantGuard();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HibernatePropertiesCustomizer.class)
    static class HibernateTenantFilter {

        @Bean
        RollingstoneTenantIdentifierResolver rollingstoneTenantIdentifierResolver() {
            return new RollingstoneTenantIdentifierResolver();
        }

        @Bean
        HibernatePropertiesCustomizer rollingstoneTenantResolver(RollingstoneTenantIdentifierResolver resolver) {
            return properties -> properties.put(MultiTenancySettings.MULTI_TENANT_IDENTIFIER_RESOLVER, resolver);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class Web {

        @Bean
        FilterRegistrationBean<TenantMdcFilter> rollingstoneTenantMdcFilter() {
            FilterRegistrationBean<TenantMdcFilter> registration = new FilterRegistrationBean<>(new TenantMdcFilter());
            // After Spring Security's filter chain (order -100), so the validated tenant is available.
            registration.setOrder(0);
            return registration;
        }
    }
}

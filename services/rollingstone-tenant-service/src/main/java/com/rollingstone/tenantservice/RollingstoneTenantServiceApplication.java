package com.rollingstone.tenantservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * rollingstone-tenant-service: the tenant registry and tenant provisioning (MAP rollingstone-tenant-service; WMS §14).
 * Starts only with BC-FIPS in approved-only mode (DEV-01).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; WMS §02 "Control plane", §14; DEV-01, DEV-03, DEV-08,
 * DEV-12.
 */
@SpringBootApplication
@EnableConfigurationProperties(TenantServiceProperties.class)
public class RollingstoneTenantServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RollingstoneTenantServiceApplication.class, args);
    }
}

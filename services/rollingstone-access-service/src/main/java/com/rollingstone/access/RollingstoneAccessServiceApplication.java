package com.rollingstone.access;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * rollingstone-access-service: who may do what, where, in each tenant (MAP rollingstone-access-service; WMS §15).
 * Starts only with BC-FIPS in approved-only mode (DEV-01).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; ADR-0006; WMS §15, §16; DEV-01, DEV-03, DEV-08, DEV-12.
 */
@SpringBootApplication
@EnableConfigurationProperties(AccessServiceProperties.class)
public class RollingstoneAccessServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RollingstoneAccessServiceApplication.class, args);
    }
}

package com.rollingstone.facility;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * rollingstone-facility-service: the physical layout of each warehouse (MAP rollingstone-facility-service; WMS §04).
 * Starts only with BC-FIPS in approved-only mode (DEV-01).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3; WMS §04, §18 "Facility"; DEV-01, DEV-03, DEV-08.
 */
@SpringBootApplication
public class RollingstoneFacilityServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RollingstoneFacilityServiceApplication.class, args);
    }
}

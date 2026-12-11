package com.rollingstone.masterdata;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * rollingstone-masterdata-service: items and business partners, with dual approval of sensitive changes (MAP
 * rollingstone-masterdata-service; WMS §04). Starts only with BC-FIPS in approved-only mode (DEV-01).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; WMS §04 "Product master", "Business partners"; ADR-0006 §5;
 * FEDRAMP §11 "Orders and suppliers"; DEV-01, DEV-03, DEV-08.
 */
@SpringBootApplication
public class RollingstoneMasterDataServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RollingstoneMasterDataServiceApplication.class, args);
    }
}

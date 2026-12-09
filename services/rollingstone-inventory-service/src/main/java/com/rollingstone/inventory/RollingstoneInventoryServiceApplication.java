package com.rollingstone.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * rollingstone-inventory-service: the only writer of inventory balances, the movement ledger and reservations
 * (MAP rollingstone-inventory-service; WMS §06). Starts only with BC-FIPS in approved-only mode (DEV-01).
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §5; WMS §06, §17, §19; DEV-01, DEV-02, DEV-03, DEV-08.
 */
@SpringBootApplication
@EnableScheduling
public class RollingstoneInventoryServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RollingstoneInventoryServiceApplication.class, args);
    }
}

package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.containers.TenantEvents;

/**
 * The inventory service trusts a tenant's issuer exactly while the tenant is active on the tenant stream (Phase 3a
 * AC2): a suspension refuses the tenant's tokens within the measured event lag, other tenants are unaffected, and a
 * new activation restores trust.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2, §6 AC2; DEV-03; FEDRAMP §5 "Token validation".
 */
class TenantTrustIT extends InventoryITBase {

    @Test
    void aSuspendedTenantIsRefusedWithinTheLagAndOthersAreUnaffected() {
        String availability = "/v1/inventory/availability?warehouseId=WH-1&sku=" + sku();
        String tokenB = humanToken("tenant-b", "controller");
        assertThat(get(availability, tokenB).statusCode()).isEqualTo(200);
        try {
            long started = System.nanoTime();
            TenantEvents.suspended(RollingstoneKeycloak.baseUrl(), "tenant-b");
            while (get(availability, tokenB).statusCode() == 200) {
                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
                pause();
            }
            Duration lag = Duration.ofNanos(System.nanoTime() - started);
            System.out.printf("Inventory: suspension to refused token %d ms%n", lag.toMillis());
            assertThat(lag).isLessThan(Duration.ofSeconds(5));
            assertThat(get(availability, tokenB).statusCode()).isEqualTo(401);
            assertThat(get(availability, humanToken("tenant-a", "controller")).statusCode()).isEqualTo(200);
        }
        finally {
            TenantEvents.activated(RollingstoneKeycloak.baseUrl(), "tenant-b");
        }
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (get(availability, tokenB).statusCode() != 200) {
            assertThat(System.nanoTime()).as("trusted again after a new activation").isLessThan(deadline);
            pause();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(25);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}

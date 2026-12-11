package com.rollingstone.facility;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.test.containers.AccessEvents;

/**
 * AC6: a scope change or a user's disabling, published by the access service, takes effect here as soon as this
 * service's projection has it, with the token the user already holds.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC6; ADR-0006 §3.
 */
class ScopeChangeIT extends FacilityITBase {

    @Test
    void aScopeChangeAndADisableTakeEffectWithTheSameToken() {
        Person admin = administrator("tenant-a", "ALL");
        String wh1 = newWarehouseId();
        String wh2 = newWarehouseId();
        warehouse(admin.token(), wh1, "Z1");
        warehouse(admin.token(), wh2, "Z1");
        Person supervisor = person("tenant-a", List.of(AccessEvents.Grant.facility(wh1)), "outbound-supervisor");
        assertThat(get("/v1/facility/warehouses/" + wh2, supervisor.token()).statusCode()).isEqualTo(404);

        scope("tenant-a", supervisor.subject(), "UserScopeChanged", "ACTIVE", List.of(AccessEvents.Grant.facility(wh2)));
        assertThat(get("/v1/facility/warehouses/" + wh2, supervisor.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/facility/warehouses/" + wh1, supervisor.token()).statusCode()).isEqualTo(404);

        scope("tenant-a", supervisor.subject(), "UserDisabled", "DISABLED", List.of(AccessEvents.Grant.facility(wh2)));
        assertThat(get("/v1/facility/warehouses/" + wh2, supervisor.token()).statusCode()).isEqualTo(401);
        assertThat(get("/v1/facility/warehouses", supervisor.token()).statusCode()).isEqualTo(401);
    }
}

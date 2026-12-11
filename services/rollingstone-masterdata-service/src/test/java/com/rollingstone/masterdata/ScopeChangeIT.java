package com.rollingstone.masterdata;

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
class ScopeChangeIT extends MasterDataITBase {

    @Test
    void aScopeChangeAndADisableTakeEffectWithTheSameToken() {
        Person maker = maintainer("tenant-a");
        Person checker = approver("tenant-a");
        String first = owner("tenant-a", maker, checker);
        String second = owner("tenant-a", maker, checker);
        String sku = newSku();
        item(maker.token(), first, sku);
        item(maker.token(), second, sku);
        Person client = person("tenant-a", List.of(new AccessEvents.Grant("ALL", null, first)), "inventory-controller");
        assertThat(get("/v1/masterdata/items/" + second + "/" + sku, client.token()).statusCode()).isEqualTo(404);

        scope("tenant-a", client.subject(), "UserScopeChanged", "ACTIVE",
                List.of(new AccessEvents.Grant("ALL", null, second)));
        assertThat(get("/v1/masterdata/items/" + second + "/" + sku, client.token()).statusCode()).isEqualTo(200);
        assertThat(get("/v1/masterdata/items/" + first + "/" + sku, client.token()).statusCode()).isEqualTo(404);

        scope("tenant-a", checker.subject(), "UserDisabled", "DISABLED", List.of(AccessEvents.Grant.facility("ALL")));
        assertThat(get("/v1/masterdata/change-requests", checker.token()).statusCode()).isEqualTo(401);
    }
}

package com.rollingstone.policy.fixture;

import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/** Fixture service for the policy starter's integration tests: warehouses, locations and an approval. */
@SpringBootApplication
public class PolicyFixtureApplication {

    @RestController
    static class FixtureController {

        private final Locations locations;
        private final PolicyChecks policy;

        FixtureController(Locations locations, PolicyChecks policy) {
            this.locations = locations;
            this.policy = policy;
        }

        @GetMapping("/v1/fixture/warehouses/{warehouseId}")
        @PreAuthorize("hasRole('inventory-controller') and @policy.facility(#warehouseId)")
        Map<String, String> warehouse(@PathVariable String warehouseId) {
            return Map.of("warehouseId", warehouseId);
        }

        @GetMapping("/v1/fixture/stock/{warehouseId}")
        @PreAuthorize("hasAuthority('SCOPE_inventory.read') and @policy.facility(#warehouseId)")
        Map<String, String> stock(@PathVariable String warehouseId) {
            return Map.of("warehouseId", warehouseId);
        }

        @GetMapping("/v1/fixture/locations")
        @PreAuthorize("hasRole('inventory-controller')")
        List<String> locations(@AuthenticationPrincipal RollingstonePrincipal principal) {
            return locations.list(TenantKey.of(principal.tenantKey()), policy.listFilter());
        }

        @PostMapping("/v1/fixture/approvals")
        @PreAuthorize("isAuthenticated()")
        Map<String, String> approve(@RequestParam String proposer, @RequestParam String proposerActorType) {
            policy.requireDifferentApprover(proposer, ActorType.valueOf(proposerActorType), "master-data-approver");
            return Map.of("approved", proposer);
        }
    }

    @Component
    @TenantScopedSqlAccess(justification = "Fixture: tenant predicate plus the scope predicate")
    public static class Locations {

        private final JdbcClient jdbc;

        Locations(DataSource dataSource) {
            this.jdbc = JdbcClient.create(dataSource);
        }

        public List<String> list(TenantKey tenant, ScopeFilter scope) {
            ScopeFilter.Predicate predicate = scope.predicate("warehouse_id", "zone", null);
            return jdbc.sql("SELECT code FROM fixture_location WHERE tenant_id = :tenant AND " + predicate.sql()
                    + " ORDER BY code")
                    .param("tenant", tenant.value())
                    .params(predicate.params())
                    .query(String.class)
                    .list();
        }
    }
}

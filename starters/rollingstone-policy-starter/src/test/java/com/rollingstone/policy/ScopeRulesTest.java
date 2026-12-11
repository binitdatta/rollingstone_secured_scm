package com.rollingstone.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstonePrincipal;

/**
 * The ADR-0006 §4 rules, without a database: deny by default, explicit ALL, zone and owner narrowing, workloads,
 * disabled users and tenant-less callers; and the SQL predicate built from grants.
 *
 * <p>Implements: ADR-0006 §4; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3; G8.
 */
class ScopeRulesTest {

    static final String SUBJECT = "0b9f6c1e-1111-4a5a-9c1d-6f0c1c2d3e4f";

    @Test
    void noScopeRecordMeansDenyWhateverTheRoles() {
        ScopePolicy policy = new ScopePolicy((tenant, subject) -> Optional.empty());
        PolicyDecision decision = policy.decide(request(person("tenant-administrator", "network-director"), "WH1", null));
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reason()).isEqualTo(PolicyDecision.NO_SCOPE);
        assertThat(decision.policyVersion()).isEqualTo(RollingstonePolicy.VERSION);
    }

    @Test
    void aFacilityGrantCoversThatFacilityOnly() {
        ScopePolicy policy = policy(ScopeGrant.facility("WH1"));
        assertThat(policy.decide(request(person(), "WH1", null)).allowed()).isTrue();
        assertThat(policy.decide(request(person(), "WH2", null)).reason()).isEqualTo(PolicyDecision.OUT_OF_SCOPE);
    }

    @Test
    void allIsTheOnlyTenantWideGrant() {
        ScopePolicy policy = policy(ScopeGrant.facility(ScopeGrant.ALL));
        assertThat(policy.decide(request(person(), "WH1", "Z1")).allowed()).isTrue();
        assertThat(policy.decide(request(person(), "WH9", null)).allowed()).isTrue();
        assertThatThrownBy(() -> new ScopeGrant(ScopeGrant.ALL, "Z1", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aZoneGrantNarrowsZoneLevelResourcesButStillShowsTheWarehouse() {
        ScopePolicy policy = policy(new ScopeGrant("WH1", "Z1", null));
        assertThat(policy.decide(request(person(), "WH1", "Z1")).allowed()).isTrue();
        assertThat(policy.decide(request(person(), "WH1", "Z2")).allowed()).isFalse();
        assertThat(policy.decide(request(person(), "WH1", null)).allowed()).as("the warehouse itself").isTrue();
    }

    @Test
    void onlyAFacilityWideGrantCoversTheEntireFacility() {
        ScopedResource configuration = ScopedResource.entireFacility("WH1");
        for (ScopeGrant narrow : new ScopeGrant[] { new ScopeGrant("WH1", "Z1", null), new ScopeGrant("WH1", null, "OWNER-1"),
                ScopeGrant.facility("WH2") }) {
            assertThat(policy(narrow).decide(new PolicyRequest(person(), "warehouse", configuration, "configure"))
                    .allowed()).as(narrow.toString()).isFalse();
        }
        for (ScopeGrant wide : new ScopeGrant[] { ScopeGrant.facility("WH1"), ScopeGrant.facility(ScopeGrant.ALL) }) {
            assertThat(policy(wide).decide(new PolicyRequest(person(), "warehouse", configuration, "configure"))
                    .allowed()).as(wide.toString()).isTrue();
        }
    }

    @Test
    void anOwnerGrantNarrowsByOwner() {
        ScopePolicy policy = policy(new ScopeGrant("WH1", null, "OWNER-1"));
        assertThat(policy.decide(new PolicyRequest(person(), "stock", new ScopedResource("WH1", null, "OWNER-1"),
                "read")).allowed()).isTrue();
        assertThat(policy.decide(new PolicyRequest(person(), "stock", new ScopedResource("WH1", null, "OWNER-2"),
                "read")).allowed()).isFalse();
    }

    @Test
    void tenantLevelDataIsReadWhateverTheFacilityAndNarrowedByOwner() {
        ScopedResource item = ScopedResource.tenantLevel("OWNER-1");
        for (ScopeGrant reaches : new ScopeGrant[] { ScopeGrant.facility("WH1"), new ScopeGrant("WH1", "Z1", null),
                new ScopeGrant("WH2", null, "OWNER-1"), ScopeGrant.facility(ScopeGrant.ALL) }) {
            assertThat(policy(reaches).decide(new PolicyRequest(person(), "item", item, "read")).allowed())
                    .as(reaches.toString()).isTrue();
        }
        assertThat(policy(new ScopeGrant("WH1", null, "OWNER-2")).decide(new PolicyRequest(person(), "item", item,
                "read")).reason()).isEqualTo(PolicyDecision.OUT_OF_SCOPE);
        assertThat(new ScopePolicy((tenant, subject) -> Optional.empty()).decide(new PolicyRequest(person(), "item",
                item, "read")).reason()).as("still deny by default").isEqualTo(PolicyDecision.NO_SCOPE);
        assertThatThrownBy(() -> ScopeGrant.facility(ScopedResource.NO_FACILITY))
                .as("no warehouse can be named like the marker").isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void changingTenantLevelDataNeedsATenantWideGrant() {
        ScopedResource item = ScopedResource.tenantWide("OWNER-1");
        ScopedResource supplier = ScopedResource.tenantWide(ScopedResource.ENTIRE);
        for (ScopeGrant narrow : new ScopeGrant[] { ScopeGrant.facility("WH1"), new ScopeGrant("WH1", null, "OWNER-1"),
                new ScopeGrant(ScopeGrant.ALL, null, "OWNER-2") }) {
            assertThat(policy(narrow).decide(new PolicyRequest(person(), "item", item, "change")).allowed())
                    .as(narrow.toString()).isFalse();
        }
        assertThat(policy(new ScopeGrant(ScopeGrant.ALL, null, "OWNER-1")).decide(new PolicyRequest(person(), "item",
                item, "change")).allowed()).isTrue();
        assertThat(policy(new ScopeGrant(ScopeGrant.ALL, null, "OWNER-1")).decide(new PolicyRequest(person(), "partner",
                supplier, "change")).allowed()).as("an owner-limited grant changes no shared partner").isFalse();
        assertThat(policy(ScopeGrant.facility(ScopeGrant.ALL)).decide(new PolicyRequest(person(), "partner", supplier,
                "change")).allowed()).isTrue();
    }

    @Test
    void disabledUsersAreDeniedEvenInScope() {
        ScopePolicy policy = new ScopePolicy((tenant, subject) -> Optional.of(new UserScopes(SUBJECT,
                UserScopes.Status.DISABLED, List.of(ScopeGrant.facility(ScopeGrant.ALL)), 3)));
        assertThat(policy.decide(request(person(), "WH1", null)).reason()).isEqualTo(PolicyDecision.USER_DISABLED);
        assertThat(new DisabledUserGate((tenant, subject) -> Optional.of(new UserScopes(SUBJECT,
                UserScopes.Status.DISABLED, List.of(), 3))).refuse(person())).contains(PolicyDecision.USER_DISABLED);
    }

    @Test
    void workloadsActingForThemselvesAreLimitedByTheirClientScopesNotFacilities() {
        ScopePolicy policy = new ScopePolicy((tenant, subject) -> {
            throw new AssertionError("workloads have no scope record");
        });
        RollingstonePrincipal workload = new RollingstonePrincipal("service-account-x", "tenant-a", "client",
                ActorType.SERVICE, Set.of(), Set.of("inventory.read"), "bearer", null);
        assertThat(policy.decide(request(workload, "WH1", null)).reason()).isEqualTo(PolicyDecision.WORKLOAD);
    }

    @Test
    void aiActorsNeedAScopeRecordLikePeople() {
        ScopePolicy policy = new ScopePolicy((tenant, subject) -> Optional.empty());
        RollingstonePrincipal ai = new RollingstonePrincipal(SUBJECT, "tenant-a", "agent", ActorType.AI, Set.of(),
                Set.of(), "bearer", null);
        assertThat(policy.decide(request(ai, "WH1", null)).allowed()).isFalse();
    }

    @Test
    void tenantLessCallersAreDenied() {
        ScopePolicy policy = policy(ScopeGrant.facility(ScopeGrant.ALL));
        RollingstonePrincipal platform = new RollingstonePrincipal(SUBJECT, null, "cli", ActorType.HUMAN,
                Set.of("platform-operator"), Set.of(), "bearer", null);
        assertThat(policy.decide(request(platform, "WH1", null)).reason()).isEqualTo(PolicyDecision.NO_TENANT);
    }

    @Test
    void theListPredicateIsBuiltFromGrantsWithBoundParameters() {
        ScopeFilter.Predicate one = ScopeFilter.of(List.of(new ScopeGrant("WH1", "Z1", null), ScopeGrant.facility("WH2")))
                .predicate("warehouse_id", "zone", null);
        assertThat(one.sql()).isEqualTo("((warehouse_id = :scope_f0 AND (zone IS NULL OR zone = :scope_z0))"
                + " OR (warehouse_id = :scope_f1))");
        assertThat(one.params()).isEqualTo(Map.of("scope_f0", "WH1", "scope_z0", "Z1", "scope_f1", "WH2"));
        assertThat(ScopeFilter.none().predicate("warehouse_id", null, null).sql()).isEqualTo("1 = 0");
        assertThat(ScopeFilter.unrestricted().predicate("warehouse_id", null, null).sql()).isEqualTo("1 = 1");
        assertThat(ScopeFilter.of(List.of(ScopeGrant.facility(ScopeGrant.ALL))).predicate("warehouse_id", null, null)
                .sql()).isEqualTo("(1 = 1)");
        assertThatThrownBy(() -> ScopeFilter.none().predicate("warehouse_id; DROP TABLE x", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theOwnerPredicateIgnoresFacilitiesAndNarrowsByOwner() {
        ScopeFilter.Predicate owners = ScopeFilter.of(List.of(new ScopeGrant("WH1", null, "OWNER-1"),
                new ScopeGrant("WH2", "Z1", "OWNER-2"))).ownerPredicate("owner_id");
        assertThat(owners.sql()).isEqualTo("((owner_id IS NULL OR owner_id = :scope_o0)"
                + " OR (owner_id IS NULL OR owner_id = :scope_o1))");
        assertThat(owners.params()).isEqualTo(Map.of("scope_o0", "OWNER-1", "scope_o1", "OWNER-2"));
        assertThat(ScopeFilter.of(List.of(new ScopeGrant("WH1", null, "OWNER-1"), ScopeGrant.facility("WH2")))
                .ownerPredicate("owner_id").sql()).as("a grant without owner sees every owner").isEqualTo("1 = 1");
        assertThat(ScopeFilter.none().ownerPredicate("owner_id").sql()).isEqualTo("1 = 0");
        assertThatThrownBy(() -> ScopeFilter.none().ownerPredicate("owner_id OR 1=1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ScopePolicy policy(ScopeGrant... grants) {
        return new ScopePolicy((tenant, subject) -> Optional.of(new UserScopes(subject, UserScopes.Status.ACTIVE,
                List.of(grants), 1)));
    }

    private static RollingstonePrincipal person(String... roles) {
        return new RollingstonePrincipal(SUBJECT, "tenant-a", "rollingstone-web", ActorType.HUMAN, Set.of(roles),
                Set.of(), "bearer", null);
    }

    private static PolicyRequest request(RollingstonePrincipal principal, String facility, String zone) {
        return new PolicyRequest(principal, "location", new ScopedResource(facility, zone, null), "read");
    }
}

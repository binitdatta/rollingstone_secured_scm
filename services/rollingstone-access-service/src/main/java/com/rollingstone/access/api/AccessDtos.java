package com.rollingstone.access.api;

import java.time.Instant;
import java.util.List;

import com.rollingstone.access.domain.UserAccess;
import com.rollingstone.access.keycloak.RealmAdminClient;
import com.rollingstone.access.persistence.AccessStore;
import com.rollingstone.policy.ScopeGrant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request and response bodies of the access API. Users carry their ID, username and enabled flag only: no email, name
 * or other personal data (FEDRAMP §10 "unnecessary PII").
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; WMS §19 "Request controls".
 */
public final class AccessDtos {

    private AccessDtos() {
    }

    public record UserSummary(String id, String username, boolean enabled) {

        static UserSummary of(RealmAdminClient.User user) {
            return new UserSummary(user.id(), user.username(), user.enabled());
        }
    }

    public record Scope(
            @NotNull @Pattern(regexp = "ALL|[A-Za-z0-9._:-]{1,64}") String facility,
            @Pattern(regexp = "[A-Za-z0-9._:-]{1,64}") String zone,
            @Pattern(regexp = "[A-Za-z0-9._:-]{1,64}") String owner) {

        static Scope of(ScopeGrant grant) {
            return new Scope(grant.facility(), grant.zone(), grant.owner());
        }

        ScopeGrant grant() {
            return new ScopeGrant(facility, zone, owner);
        }
    }

    public record ScopesRequest(@NotNull @Size(max = 100) List<@Valid @NotNull Scope> scopes) {
    }

    public record AccessView(String status, List<Scope> scopes, long version) {

        static AccessView of(UserAccess access) {
            return new AccessView(access.status().name(), access.grants().stream().map(Scope::of).toList(),
                    access.version());
        }
    }

    public record UserView(String id, String username, boolean enabled, List<String> roles, AccessView access) {
    }

    public record RoleView(String name, String description, boolean privileged) {

        static RoleView of(RealmAdminClient.Role role) {
            return new RoleView(role.name(), role.description(), role.privileged());
        }
    }

    public record BootstrapRequest(@NotNull @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
            String userId) {
    }

    public record BootstrapView(String result) {
    }

    public record HistoryView(long version, String status, List<Scope> scopes, String change, String changedBy,
            Instant changedAt) {

        static HistoryView of(AccessStore.HistoryEntry entry) {
            return new HistoryView(entry.version(), entry.status().name(), entry.grants().stream().map(Scope::of).toList(),
                    entry.change().name(), entry.changedBy(), entry.changedAt());
        }
    }
}

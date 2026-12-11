package com.rollingstone.access.service;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;

import org.springframework.stereotype.Service;

import com.rollingstone.access.AccessServiceProperties;
import com.rollingstone.access.domain.AccessProblems;
import com.rollingstone.access.domain.UserAccess;
import com.rollingstone.access.keycloak.RealmAdminClient;
import com.rollingstone.access.keycloak.RealmAdminClient.Role;
import com.rollingstone.access.keycloak.RealmAdminClient.User;
import com.rollingstone.access.persistence.AccessStore;
import com.rollingstone.audit.Audited;
import com.rollingstone.messaging.outbox.DomainEvents;
import com.rollingstone.policy.AccessEventPayloads;
import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.policy.ScopeGrant;
import com.rollingstone.policy.UserScopes;
import com.rollingstone.tenant.TenantKey;

/**
 * Tenant administration of people (WMS §15, §16; ADR-0006): role grants in the tenant's realm, scope assignments, and
 * disabling a user. Every operation is in the caller's own tenant, from the validated token (DEV-03), and:
 * <ul>
 * <li><b>separation of duties</b>: nobody changes their own roles, scopes or status (403);</li>
 * <li><b>privileged roles</b> (the template's {@code rollingstone-privileged} marker) are neither granted nor revoked
 * here in Phase 3a;</li>
 * <li><b>scope changes and disables</b> need If-Match, write a history row, and publish {@code UserScopeChanged} or
 * {@code UserDisabled} in the same transaction, so every service's projection follows (ADR-0006 §3);</li>
 * <li>every change is audited ({@code @Audited}): in the same transaction as the change, or as a FAILURE.</li>
 * </ul>
 * Users are never created here and no password passes through this service (Phase 3a §3.2).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; ADR-0006 §3, §4, §5; WMS §15 "Separation of duties",
 * "Lifecycle", §16, §19 "Concurrency"; FEDRAMP §4 "Account management", §10.
 */
@Service
public class AccessAdministration {

    static final String TENANT_ADMINISTRATOR = "tenant-administrator";

    /** At most this many grants per user. */
    public static final int MAX_GRANTS = 100;

    private final RealmAdminClient keycloak;
    private final AccessStore store;
    private final DomainEvents events;
    private final PolicyChecks policy;
    private final AccessServiceProperties properties;
    private final Clock clock;

    public AccessAdministration(RealmAdminClient keycloak, AccessStore store, DomainEvents events, PolicyChecks policy,
            AccessServiceProperties properties, Clock clock) {
        this.keycloak = keycloak;
        this.store = store;
        this.events = events;
        this.policy = policy;
        this.properties = properties;
        this.clock = clock;
    }

    public record UserDetail(User user, List<String> roles, UserAccess access) {
    }

    public List<User> users(TenantKey tenant, String search, int first, int max) {
        return keycloak.users(tenant, search, Math.max(0, first), Math.clamp(max, 1, properties.getMaxPageSize()));
    }

    public UserDetail user(TenantKey tenant, String userId) {
        User user = existing(tenant, userId);
        return new UserDetail(user, keycloak.realmRoles(tenant, userId), store.find(tenant, userId));
    }

    public List<Role> roles(TenantKey tenant) {
        return keycloak.roles(tenant);
    }

    @Audited(action = "access.role.grant", resource = "user", resourceId = "#userId + '/role/' + #role")
    public void grantRole(TenantKey tenant, String userId, String role) {
        policy.requireNotSelf(userId);
        existing(tenant, userId);
        grantable(tenant, role);
        keycloak.grantRealmRole(tenant, userId, role);
    }

    @Audited(action = "access.role.revoke", resource = "user", resourceId = "#userId + '/role/' + #role")
    public void revokeRole(TenantKey tenant, String userId, String role) {
        policy.requireNotSelf(userId);
        existing(tenant, userId);
        grantable(tenant, role);
        keycloak.revokeRealmRole(tenant, userId, role);
    }

    @Audited(action = "access.scopes.set", resource = "user", resourceId = "#userId")
    public UserAccess setScopes(TenantKey tenant, String userId, String ifMatch, List<ScopeGrant> grants,
            String callerSubject) {
        policy.requireNotSelf(userId);
        existing(tenant, userId);
        UserAccess current = store.find(tenant, userId);
        precondition(current, ifMatch);
        if (current.disabled()) {
            throw AccessProblems.userDisabled();
        }
        List<ScopeGrant> distinct = List.copyOf(new LinkedHashSet<>(grants));
        if (distinct.size() > MAX_GRANTS) {
            throw AccessProblems.invalidScopes("At most " + MAX_GRANTS + " scopes per user.");
        }
        UserAccess changed = store.write(tenant, userId, current.version(), UserScopes.Status.ACTIVE, distinct,
                AccessStore.Change.SCOPES, callerSubject, clock.instant()).orElseThrow(AccessProblems::preconditionFailed);
        events.append(tenant, AccessEventPayloads.USER_SCOPE_CHANGED, null, AccessEventPayloads.AGGREGATE_TYPE, userId,
                changed.version(), null, AccessEventPayloads.payload(changed.scopes()));
        return changed;
    }

    /**
     * Disables the user in Keycloak and ends their sessions first, then records the status and publishes
     * {@code UserDisabled}. If the database write fails after Keycloak succeeded, the user cannot sign in and a retry
     * completes the rest. Disabling a disabled user repeats the Keycloak part and changes nothing else.
     */
    @Audited(action = "access.user.disable", resource = "user", resourceId = "#userId")
    public UserAccess disable(TenantKey tenant, String userId, String ifMatch, String callerSubject) {
        policy.requireNotSelf(userId);
        existing(tenant, userId);
        UserAccess current = store.find(tenant, userId);
        if (current.disabled()) {
            keycloak.disableAndSignOut(tenant, userId);
            return current;
        }
        precondition(current, ifMatch);
        keycloak.disableAndSignOut(tenant, userId);
        UserAccess disabled = store.write(tenant, userId, current.version(), UserScopes.Status.DISABLED,
                current.grants(), AccessStore.Change.DISABLED, callerSubject, clock.instant())
                .orElseThrow(AccessProblems::preconditionFailed);
        events.append(tenant, AccessEventPayloads.USER_DISABLED, null, AccessEventPayloads.AGGREGATE_TYPE, userId,
                disabled.version(), null, AccessEventPayloads.payload(disabled.scopes()));
        return disabled;
    }

    /** What {@link #bootstrapAdministrator} did. */
    public enum BootstrapResult {
        /** The administrator had no scope record; they now hold ALL. */
        GRANTED,
        /** The administrator already had a scope record, which is never overwritten here. */
        UNCHANGED
    }

    /**
     * Gives a tenant's first administrator tenant-wide scope ({@code ALL}) during provisioning, so that someone can
     * configure the tenant at all: separation of duties stops them setting their own scopes, and roles never imply
     * scope (ADR-0006 §4). Called only by {@code rollingstone-tenant-service-client} with {@code access.bootstrap}.
     * <ul>
     * <li>The user must hold {@code tenant-administrator} in the realm (404 otherwise, like an unknown user).</li>
     * <li>It works once: if the user has any scope record, whatever it holds, nothing changes (UNCHANGED). So a
     * repeated provisioning request never widens or restores scopes another administrator has set since.</li>
     * </ul>
     * Audited, with the tenant service as the actor, and published as {@code UserScopeChanged}.
     */
    @Audited(action = "access.scopes.bootstrap", resource = "user", resourceId = "#userId")
    public BootstrapResult bootstrapAdministrator(TenantKey tenant, String userId, String callerClient) {
        existing(tenant, userId);
        if (!keycloak.realmRoles(tenant, userId).contains(TENANT_ADMINISTRATOR)) {
            throw AccessProblems.userNotFound();
        }
        if (store.record(tenant, userId).isPresent()) {
            return BootstrapResult.UNCHANGED;
        }
        UserAccess granted = store.write(tenant, userId, 0, UserScopes.Status.ACTIVE, List.of(ScopeGrant.facility(ScopeGrant.ALL)),
                AccessStore.Change.SCOPES, callerClient, clock.instant()).orElse(null);
        if (granted == null) {
            return BootstrapResult.UNCHANGED; // written concurrently: never overwritten
        }
        events.append(tenant, AccessEventPayloads.USER_SCOPE_CHANGED, null, AccessEventPayloads.AGGREGATE_TYPE, userId,
                granted.version(), null, AccessEventPayloads.payload(granted.scopes()));
        return BootstrapResult.GRANTED;
    }

    public List<AccessStore.HistoryEntry> history(TenantKey tenant, String userId) {
        existing(tenant, userId);
        return store.history(tenant, userId);
    }

    private User existing(TenantKey tenant, String userId) {
        return keycloak.user(tenant, userId).orElseThrow(AccessProblems::userNotFound);
    }

    private void grantable(TenantKey tenant, String role) {
        Role found = keycloak.roles(tenant).stream().filter(candidate -> candidate.name().equals(role)).findFirst()
                .orElseThrow(AccessProblems::roleNotFound);
        if (found.privileged()) {
            throw AccessProblems.privilegedRole();
        }
    }

    private static void precondition(UserAccess current, String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw AccessProblems.preconditionRequired();
        }
        if (!current.etag().equals(ifMatch.trim())) {
            throw AccessProblems.preconditionFailed();
        }
    }
}

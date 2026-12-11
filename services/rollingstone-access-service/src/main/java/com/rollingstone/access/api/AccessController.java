package com.rollingstone.access.api;

import java.util.List;
import java.util.regex.Pattern;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.access.api.AccessDtos.AccessView;
import com.rollingstone.access.api.AccessDtos.BootstrapRequest;
import com.rollingstone.access.api.AccessDtos.BootstrapView;
import com.rollingstone.access.api.AccessDtos.HistoryView;
import com.rollingstone.access.api.AccessDtos.RoleView;
import com.rollingstone.access.api.AccessDtos.ScopesRequest;
import com.rollingstone.access.api.AccessDtos.UserSummary;
import com.rollingstone.access.api.AccessDtos.UserView;
import com.rollingstone.access.domain.AccessProblems;
import com.rollingstone.access.domain.UserAccess;
import com.rollingstone.access.keycloak.KeycloakException;
import com.rollingstone.access.service.AccessAdministration;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;

import jakarta.validation.Valid;

/**
 * The access API for tenant administrators: users, the role catalog, role grants, scopes and disabling, all in the
 * caller's own tenant (DEV-03). Another tenant's user is indistinguishable from a missing one (404, ADR-0002).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; ADR-0006; WMS §15, §16, §19; FEDRAMP §4, §5.
 */
@RestController
@Validated
@RequestMapping("/v1/access")
public class AccessController {

    /** A person (never a workload or an agent) holding the tenant administrator role, in a tenant realm. */
    static final String TENANT_ADMINISTRATOR = "hasRole('tenant-administrator') and principal.tenantKey() != null"
            + " and principal.actorType() == T(com.rollingstone.security.token.ActorType).HUMAN";

    /**
     * Provisioning only: the tenant service's workload client in the tenant's own realm, with {@code access.bootstrap}.
     * No person, and no other workload, can call it.
     */
    static final String TENANT_PROVISIONING = "hasAuthority('SCOPE_access.bootstrap') and principal.tenantKey() != null"
            + " and principal.actorType() == T(com.rollingstone.security.token.ActorType).SERVICE"
            + " and principal.clientId() == 'rollingstone-tenant-service-client'";

    /** Keycloak user IDs. */
    private static final Pattern USER_ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern ROLE = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    private final AccessAdministration administration;

    public AccessController(AccessAdministration administration) {
        this.administration = administration;
    }

    @GetMapping("/users")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public List<UserSummary> users(@AuthenticationPrincipal RollingstonePrincipal principal,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "0") int first,
            @RequestParam(defaultValue = "50") int max) {
        if (search != null && search.length() > 64) {
            throw AccessProblems.invalidScopes("search is at most 64 characters");
        }
        return administration.users(tenant(principal), search, first, max).stream().map(UserSummary::of).toList();
    }

    @GetMapping("/users/{userId}")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public ResponseEntity<UserView> user(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String userId) {
        AccessAdministration.UserDetail detail = administration.user(tenant(principal), userId(userId));
        return ResponseEntity.ok().eTag(detail.access().etag()).cacheControl(CacheControl.noStore())
                .body(new UserView(detail.user().id(), detail.user().username(), detail.user().enabled(),
                        detail.roles(), AccessView.of(detail.access())));
    }

    @GetMapping("/users/{userId}/history")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public List<HistoryView> history(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String userId) {
        return administration.history(tenant(principal), userId(userId)).stream().map(HistoryView::of).toList();
    }

    @GetMapping("/roles")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public List<RoleView> roles(@AuthenticationPrincipal RollingstonePrincipal principal) {
        return administration.roles(tenant(principal)).stream().map(RoleView::of).toList();
    }

    @PutMapping("/users/{userId}/roles/{role}")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public ResponseEntity<Void> grantRole(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String userId, @PathVariable String role) {
        administration.grantRole(tenant(principal), userId(userId), role(role));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/users/{userId}/roles/{role}")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public ResponseEntity<Void> revokeRole(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String userId, @PathVariable String role) {
        administration.revokeRole(tenant(principal), userId(userId), role(role));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/users/{userId}/scopes")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public ResponseEntity<AccessView> setScopes(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String userId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ScopesRequest request) {
        List<com.rollingstone.policy.ScopeGrant> grants;
        try {
            grants = request.scopes().stream().map(AccessDtos.Scope::grant).toList();
        }
        catch (IllegalArgumentException ex) {
            throw AccessProblems.invalidScopes(ex.getMessage());
        }
        return view(administration.setScopes(tenant(principal), userId(userId), ifMatch, grants, principal.subject()));
    }

    @PostMapping("/users/{userId}/disable")
    @PreAuthorize(TENANT_ADMINISTRATOR)
    public ResponseEntity<AccessView> disable(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String userId, @RequestHeader(name = "If-Match", required = false) String ifMatch) {
        return view(administration.disable(tenant(principal), userId(userId), ifMatch, principal.subject()));
    }

    /** Provisioning gives the tenant's first administrator scope ALL, once (ADR-0006 §4; Phase 3a §3.1 step 6). */
    @PostMapping("/bootstrap/administrator-scope")
    @PreAuthorize(TENANT_PROVISIONING)
    public BootstrapView bootstrapAdministrator(@AuthenticationPrincipal RollingstonePrincipal principal,
            @Valid @RequestBody BootstrapRequest request) {
        return new BootstrapView(administration.bootstrapAdministrator(tenant(principal), request.userId(),
                principal.clientId()).name());
    }

    /** Keycloak failed: 502, and nothing was recorded (the transaction rolled back; the FAILURE was audited). */
    @ExceptionHandler(KeycloakException.class)
    ResponseEntity<Object> keycloakUnavailable(KeycloakException ex) {
        ErrorResponseException problem = AccessProblems.identityProviderUnavailable();
        return ResponseEntity.status(problem.getStatusCode()).body(problem.getBody());
    }

    private static ResponseEntity<AccessView> view(UserAccess access) {
        return ResponseEntity.ok().eTag(access.etag()).cacheControl(CacheControl.noStore()).body(AccessView.of(access));
    }

    private static TenantKey tenant(RollingstonePrincipal principal) {
        return TenantKey.of(principal.tenantKey());
    }

    /** A malformed ID cannot name a user in the caller's realm: 404, like any unknown user. */
    private static String userId(String userId) {
        if (!USER_ID.matcher(userId).matches()) {
            throw AccessProblems.userNotFound();
        }
        return userId;
    }

    private static String role(String role) {
        if (!ROLE.matcher(role).matches()) {
            throw AccessProblems.roleNotFound();
        }
        return role;
    }
}

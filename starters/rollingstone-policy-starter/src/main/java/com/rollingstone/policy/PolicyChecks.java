package com.rollingstone.policy;

import java.util.Optional;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.rollingstone.audit.AuditEvent;
import com.rollingstone.audit.AuditEvent.AuditOutcome;
import com.rollingstone.audit.AuditEvent.AuthorizationDecision;
import com.rollingstone.audit.AuditEventFactory;
import com.rollingstone.audit.AuditRecorder;
import com.rollingstone.security.token.ActorType;
import com.rollingstone.security.token.RollingstoneAuthenticationToken;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantResourceNotFoundException;

/**
 * The {@code @policy} bean: scope checks for handlers and services, list filters for queries, and the maker-checker
 * check (ADR-0006).
 * <ul>
 * <li>A resource outside the caller's scope is reported as <b>404</b>, exactly like another tenant's (ADR-0002;
 * ADR-0006 §4), and the denial is audited with its reason and the policy version.</li>
 * <li>Use in {@code @PreAuthorize} together with the role or OAuth scope, which gives 403 when missing:
 * {@code @PreAuthorize("hasRole('inventory-controller') and @policy.facility(#warehouseId)")}. {@link #facility}
 * returns {@code true} or throws the 404.</li>
 * </ul>
 *
 * <p>Implements: ADR-0006 §1, §4, §5, §6; WMS §15 "Policy checks", "Separation of duties"; FEDRAMP §11, §18 "Execution".
 */
public class PolicyChecks {

    private final RollingstonePolicy policy;
    private final UserScopeSource scopes;
    private final AuditRecorder audit;
    private final AuditEventFactory auditEvents;

    public PolicyChecks(RollingstonePolicy policy, UserScopeSource scopes, AuditRecorder audit,
            AuditEventFactory auditEvents) {
        this.policy = policy;
        this.scopes = scopes;
        this.audit = audit;
        this.auditEvents = auditEvents;
    }

    /** Requires read access to a warehouse; for {@code @PreAuthorize}. Returns {@code true} or throws a 404. */
    public boolean facility(String warehouseId) {
        requireInScope("warehouse", warehouseId, ScopedResource.facility(warehouseId), "read");
        return true;
    }

    /**
     * For {@code @PreAuthorize}: the caller's scope covers the whole facility (a grant on it, or ALL, with no zone and
     * no owner), as configuring it needs. Otherwise the denial is audited and the answer is 404 (ADR-0006 §4).
     */
    public boolean entireFacility(String warehouseId) {
        requireInScope("warehouse", warehouseId, ScopedResource.entireFacility(warehouseId), "configure");
        return true;
    }

    /**
     * Requires the caller's scope to cover the resource; otherwise audits the denial and throws a 404.
     *
     * @param resourceType e.g. {@code location}
     * @param resourceId the resource's identifier, for the audit record
     */
    public void requireInScope(String resourceType, String resourceId, ScopedResource resource, String action) {
        PolicyDecision decision = decide(resourceType, resource, action);
        if (!decision.allowed()) {
            audit.recordIndependently(auditEvents.forCurrentCaller(AuditEvent.AUTHORIZATION, resourceType + "." + action,
                    resourceType + "/" + resourceId, AuthorizationDecision.DENY, AuditOutcome.DENIED, decision.reason()));
            throw new TenantResourceNotFoundException();
        }
    }

    /** The decision itself, without auditing or throwing. */
    public PolicyDecision decide(String resourceType, ScopedResource resource, String action) {
        return policy.decide(new PolicyRequest(principal(), resourceType, resource, action));
    }

    /** The caller's scope for filtering a list in SQL (ADR-0006 §4). */
    public ScopeFilter listFilter() {
        RollingstonePrincipal principal = principal();
        if (principal.tenantKey() == null) {
            return ScopeFilter.none();
        }
        if (principal.actorType() == ActorType.SERVICE) {
            return ScopeFilter.unrestricted();
        }
        Optional<UserScopes> user = scopes.find(TenantKey.of(principal.tenantKey()), principal.subject());
        return user.isEmpty() || user.get().disabled() ? ScopeFilter.none() : ScopeFilter.of(user.get().grants());
    }

    /**
     * Maker-checker (ADR-0006 §5): the caller approves a change proposed by someone else. The caller must hold the
     * approver role, must not be the proposer (holding both roles does not lift this), and an AI actor never approves
     * an AI proposal (FEDRAMP §18 "Execution"). Throws {@link AccessDeniedException} (403, audited).
     */
    public void requireDifferentApprover(String proposerSubject, ActorType proposerActorType, String approverRole) {
        RollingstonePrincipal approver = principal();
        if (!approver.roles().contains(approverRole)) {
            throw new AccessDeniedException("The approver role is required");
        }
        if (approver.subject().equals(proposerSubject)) {
            throw new AccessDeniedException("Separation of duties: nobody approves their own change");
        }
        if (approver.actorType() == ActorType.AI && proposerActorType == ActorType.AI) {
            throw new AccessDeniedException("Separation of duties: an AI actor never approves an AI proposal");
        }
    }

    /**
     * Separation of duties for administration (WMS §15): nobody changes their own roles, scopes or status.
     * Throws {@link AccessDeniedException} (403, audited).
     */
    public void requireNotSelf(String targetSubject) {
        if (principal().subject().equals(targetSubject)) {
            throw new AccessDeniedException("Separation of duties: nobody changes their own access");
        }
    }

    private static RollingstonePrincipal principal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof RollingstoneAuthenticationToken token) {
            return token.rollingstonePrincipal();
        }
        throw new AccessDeniedException("No authenticated caller");
    }
}

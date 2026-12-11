package com.rollingstone.masterdata.service;

import java.time.Clock;
import java.util.List;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.audit.Audited;
import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataProblems;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeStatus;
import com.rollingstone.masterdata.domain.MasterDataTypes.TargetType;
import com.rollingstone.masterdata.domain.Partner;
import com.rollingstone.masterdata.domain.SensitiveValues;
import com.rollingstone.masterdata.persistence.ChangeRequestStore;
import com.rollingstone.masterdata.persistence.ItemStore;
import com.rollingstone.masterdata.persistence.PartnerStore;
import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.policy.ScopedResource;
import com.rollingstone.tenant.TenantKey;

/**
 * The checker's side of dual approval (ADR-0006 §5; FEDRAMP §11 "Orders and suppliers"; WMS §15 "Separation of
 * duties"):
 * <ul>
 * <li>only a person with {@code master-data-approver} decides, and never on their own proposal, even holding both
 * roles; an AI actor never approves an AI proposal (FEDRAMP §18). Refusals are 403, audited;</li>
 * <li>the approver's scope must allow the change itself (a tenant-wide grant, narrowed to the owner if any): 404
 * otherwise;</li>
 * <li>approval applies the proposed values only while the record still has the values the proposal saw (409 otherwise),
 * in one transaction with the decision, the record's event (its causation is the request) and the audit record;</li>
 * <li>a request is decided once; the maker may withdraw it while it is pending.</li>
 * </ul>
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §6 AC8, AC12; ADR-0006 §5; WMS §15, §19; FEDRAMP §11, §18.
 */
@Service
public class ChangeApprovals {

    /** The checker's role (WMS §16 revision R6; G9). */
    public static final String APPROVER_ROLE = "master-data-approver";

    private final ChangeRequestStore requests;
    private final PartnerStore partners;
    private final ItemStore items;
    private final MasterDataWriter writer;
    private final PolicyChecks policy;
    private final SensitiveValues sensitive;
    private final Clock clock;

    public ChangeApprovals(ChangeRequestStore requests, PartnerStore partners, ItemStore items, MasterDataWriter writer,
            PolicyChecks policy, JsonMapper json, Clock clock) {
        this.requests = requests;
        this.partners = partners;
        this.items = items;
        this.writer = writer;
        this.policy = policy;
        this.sensitive = new SensitiveValues(json);
        this.clock = clock;
    }

    public List<ChangeRequest> requests(TenantKey tenant, ChangeStatus status, TargetType targetType, String targetId,
            int limit, ScopeFilter scope) {
        return requests.list(tenant, status, targetType, targetId, limit, scope);
    }

    /** A request whose record is in the caller's scope; otherwise 404 (ADR-0006 §4). */
    public ChangeRequest request(TenantKey tenant, String requestId) {
        ChangeRequest request = requests.find(tenant, requestId).orElseThrow(MasterDataProblems::notFound);
        policy.requireInScope("change-request", requestId, ScopedResource.tenantLevel(request.ownerId()), "read");
        return request;
    }

    @Audited(action = "masterdata.change.approve", resource = "change-request", resourceId = "#requestId")
    public ChangeRequest approve(TenantKey tenant, String requestId, String ifMatch, String reason, Actor checker) {
        ChangeRequest request = decidable(tenant, requestId, ifMatch);
        if (request.targetType() == TargetType.PARTNER) {
            Partner current = partners.find(tenant, request.targetId()).orElseThrow(MasterDataProblems::stale);
            if (!sensitive.of(request.kind(), current).equals(request.before())) {
                throw MasterDataProblems.stale();
            }
            writer.update(tenant, current, sensitive.apply(request.kind(), current, request.after()), checker,
                    request.requestId());
        }
        else {
            String[] key = request.targetId().split("/", 2);
            Item current = items.find(tenant, key[0], key[1]).orElseThrow(MasterDataProblems::stale);
            if (!sensitive.of(request.kind(), current).equals(request.before())) {
                throw MasterDataProblems.stale();
            }
            writer.update(tenant, current, sensitive.apply(request.kind(), current, request.after()), checker,
                    request.requestId());
        }
        return decide(tenant, request, ChangeStatus.APPROVED, checker, reason);
    }

    @Audited(action = "masterdata.change.reject", resource = "change-request", resourceId = "#requestId")
    public ChangeRequest reject(TenantKey tenant, String requestId, String ifMatch, String reason, Actor checker) {
        ChangeRequest request = decidable(tenant, requestId, ifMatch);
        return decide(tenant, request, ChangeStatus.REJECTED, checker, reason);
    }

    /** The maker takes back their own pending proposal; nobody else can. */
    @Audited(action = "masterdata.change.withdraw", resource = "change-request", resourceId = "#requestId")
    public ChangeRequest withdraw(TenantKey tenant, String requestId, String ifMatch, String reason, Actor maker) {
        ChangeRequest request = pending(tenant, requestId, ifMatch);
        if (!request.makerSubject().equals(maker.subject())) {
            throw new AccessDeniedException("Only the person who proposed a change withdraws it");
        }
        if (!requests.decide(tenant, requestId, request.version(), ChangeStatus.WITHDRAWN, null, null, reason,
                clock.instant())) {
            throw MasterDataProblems.preconditionFailed();
        }
        return requests.find(tenant, requestId).orElseThrow();
    }

    /** Pending, in the checker's scope for the change itself, and proposed by someone else. */
    private ChangeRequest decidable(TenantKey tenant, String requestId, String ifMatch) {
        ChangeRequest request = pending(tenant, requestId, ifMatch);
        policy.requireInScope("change-request", requestId, ScopedResource.tenantWide(
                request.targetType() == TargetType.PARTNER ? ScopedResource.ENTIRE : request.ownerId()), "decide");
        policy.requireDifferentApprover(request.makerSubject(), request.makerActorType(), APPROVER_ROLE);
        return request;
    }

    private ChangeRequest pending(TenantKey tenant, String requestId, String ifMatch) {
        ChangeRequest request = request(tenant, requestId);
        Preconditions.require(request.etag(), ifMatch);
        if (request.status() != ChangeStatus.PENDING) {
            throw MasterDataProblems.decided();
        }
        return request;
    }

    private ChangeRequest decide(TenantKey tenant, ChangeRequest request, ChangeStatus status, Actor checker,
            String reason) {
        if (!requests.decide(tenant, request.requestId(), request.version(), status, checker.subject(), checker.type(),
                reason, clock.instant())) {
            throw MasterDataProblems.preconditionFailed();
        }
        return requests.find(tenant, request.requestId()).orElseThrow();
    }
}

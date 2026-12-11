package com.rollingstone.masterdata.api;

import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.masterdata.api.MasterDataDtos.ChangeConversions;
import com.rollingstone.masterdata.api.MasterDataDtos.ChangeIdentifiers;
import com.rollingstone.masterdata.api.MasterDataDtos.ChangeRequestView;
import com.rollingstone.masterdata.api.MasterDataDtos.ChangeTracking;
import com.rollingstone.masterdata.api.MasterDataDtos.CreateItem;
import com.rollingstone.masterdata.api.MasterDataDtos.CreatePartner;
import com.rollingstone.masterdata.api.MasterDataDtos.IdentifierBody;
import com.rollingstone.masterdata.api.MasterDataDtos.ItemPage;
import com.rollingstone.masterdata.api.MasterDataDtos.ItemSummary;
import com.rollingstone.masterdata.api.MasterDataDtos.ItemView;
import com.rollingstone.masterdata.api.MasterDataDtos.PartnerPage;
import com.rollingstone.masterdata.api.MasterDataDtos.PartnerSummary;
import com.rollingstone.masterdata.api.MasterDataDtos.PartnerView;
import com.rollingstone.masterdata.api.MasterDataDtos.Reason;
import com.rollingstone.masterdata.api.MasterDataDtos.Rejection;
import com.rollingstone.masterdata.api.MasterDataDtos.UpdateItem;
import com.rollingstone.masterdata.api.MasterDataDtos.UpdatePartner;
import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.Item;
import com.rollingstone.masterdata.domain.MasterDataProblems;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeStatus;
import com.rollingstone.masterdata.domain.MasterDataTypes.PartnerType;
import com.rollingstone.masterdata.domain.MasterDataTypes.Status;
import com.rollingstone.masterdata.domain.MasterDataTypes.TargetType;
import com.rollingstone.masterdata.domain.Partner;
import com.rollingstone.masterdata.service.Actor;
import com.rollingstone.masterdata.service.ChangeApprovals;
import com.rollingstone.masterdata.service.MasterDataAdministration;
import com.rollingstone.policy.PolicyChecks;
import com.rollingstone.security.token.RollingstonePrincipal;
import com.rollingstone.tenant.TenantKey;

import jakarta.validation.Valid;

/**
 * The master-data API, in the caller's own tenant (DEV-03). Authorization has two layers (ADR-0006 §4):
 * <ul>
 * <li>the role, here: a missing role is 403. Anyone of the tenant reads; {@code master-data-maintainer} creates,
 * changes and proposes; {@code master-data-approver} approves and rejects (WMS §16 revision R6);</li>
 * <li>the scope, in the services: master data belongs to no facility, so any grant reads it, narrowed by owner, and
 * changing it needs a tenant-wide grant; out of scope is 404, and lists are filtered in SQL.</li>
 * </ul>
 * A sensitive change answers 202 with its change request: nothing has changed yet (ADR-0006 §5). Records carry an ETag
 * and need If-Match (WMS §19). Workloads are refused: other services read master data from its events.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §6 AC8; WMS §04; WMS §16 (revision R6), §19; ADR-0006.
 */
@RestController
@Validated
@RequestMapping("/v1/masterdata")
public class MasterDataController {

    private static final String PERSON_IN_TENANT = "principal.tenantKey() != null"
            + " and principal.actorType() == T(com.rollingstone.security.token.ActorType).HUMAN";

    /** Reading items and partners: any person of the tenant, as far as their scope reaches. */
    static final String READ = PERSON_IN_TENANT;

    /** Creating, changing and proposing: the maker. */
    static final String MAINTAIN = "hasRole('master-data-maintainer') and " + PERSON_IN_TENANT;

    /** Approving and rejecting: the checker. */
    static final String APPROVE = "hasRole('" + ChangeApprovals.APPROVER_ROLE + "') and " + PERSON_IN_TENANT;

    /** The change requests themselves: makers and checkers. */
    static final String REVIEW = "hasAnyRole('master-data-maintainer', '" + ChangeApprovals.APPROVER_ROLE + "') and "
            + PERSON_IN_TENANT;

    private static final int MAX_PAGE = 500;

    private final MasterDataAdministration administration;
    private final ChangeApprovals approvals;
    private final PolicyChecks policy;

    public MasterDataController(MasterDataAdministration administration, ChangeApprovals approvals, PolicyChecks policy) {
        this.administration = administration;
        this.approvals = approvals;
        this.policy = policy;
    }

    // Business partners

    @GetMapping("/partners")
    @PreAuthorize(READ)
    public PartnerPage partners(@AuthenticationPrincipal RollingstonePrincipal principal,
            @RequestParam(required = false) PartnerType type, @RequestParam(required = false) Status status,
            @RequestParam(required = false) String after, @RequestParam(defaultValue = "100") int limit) {
        List<Partner> page = administration.partners(tenant(principal), type, status, after, limit(limit),
                policy.listFilter());
        return new PartnerPage(page.stream().map(PartnerSummary::of).toList(),
                page.size() == limit ? page.getLast().partnerId() : null);
    }

    @GetMapping("/partners/{partnerId}")
    @PreAuthorize(READ)
    public ResponseEntity<PartnerView> partner(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String partnerId) {
        return view(tenant(principal), administration.partner(tenant(principal), partnerId), HttpStatus.OK);
    }

    /** 201; a supplier, carrier or inventory owner is INACTIVE until its activation is approved. */
    @PostMapping("/partners")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<PartnerView> createPartner(@AuthenticationPrincipal RollingstonePrincipal principal,
            @Valid @RequestBody CreatePartner body) {
        MasterDataAdministration.CreatedPartner created = administration.createPartner(tenant(principal),
                body.partner(), body.reason(), actor(principal));
        return ResponseEntity.status(HttpStatus.CREATED).eTag(created.partner().etag())
                .cacheControl(CacheControl.noStore()).body(PartnerView.of(created.partner(),
                        created.activation() == null ? null : created.activation().requestId()));
    }

    @PutMapping("/partners/{partnerId}")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<PartnerView> updatePartner(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String partnerId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody UpdatePartner body) {
        return view(tenant(principal), administration.updatePartner(tenant(principal), partnerId, ifMatch, body.name(),
                body.addressOrNone(), body.timeZone(), body.windowsOrNone(), actor(principal)), HttpStatus.OK);
    }

    /** Always a change request (202), applied when a different person approves it. */
    @PutMapping("/partners/{partnerId}/identifiers")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<ChangeRequestView> proposeIdentifiers(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String partnerId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ChangeIdentifiers body) {
        return view(administration.proposeIdentifiers(tenant(principal), partnerId, ifMatch,
                body.identifiers().stream().map(IdentifierBody::identifier).toList(), body.reason(), actor(principal)),
                HttpStatus.ACCEPTED);
    }

    /** 200 for a store or customer destination; 202 with a change request for a supplier, carrier or owner. */
    @PostMapping("/partners/{partnerId}/activate")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<?> activate(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String partnerId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody(required = false) Reason body) {
        return statusChange(principal, partnerId, ifMatch, Status.ACTIVE, body);
    }

    @PostMapping("/partners/{partnerId}/deactivate")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<?> deactivate(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String partnerId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody(required = false) Reason body) {
        return statusChange(principal, partnerId, ifMatch, Status.INACTIVE, body);
    }

    // Items

    /** {@code after} is the {@code next} of the previous page: {@code <owner>/<sku>}. */
    @GetMapping("/items")
    @PreAuthorize(READ)
    public ItemPage items(@AuthenticationPrincipal RollingstonePrincipal principal,
            @RequestParam(required = false) String ownerId, @RequestParam(required = false) Status status,
            @RequestParam(required = false) String after, @RequestParam(defaultValue = "100") int limit) {
        String[] cursor = after == null ? null : after.split("/", 2);
        if (cursor != null && cursor.length != 2) {
            throw MasterDataProblems.invalid("after is <owner>/<sku>, the next of the previous page.");
        }
        List<Item> page = administration.items(tenant(principal), ownerId, status, cursor == null ? null : cursor[0],
                cursor == null ? null : cursor[1], limit(limit), policy.listFilter());
        return new ItemPage(page.stream().map(ItemSummary::of).toList(),
                page.size() == limit ? page.getLast().aggregateId() : null);
    }

    @GetMapping("/items/{ownerId}/{sku}")
    @PreAuthorize(READ)
    public ResponseEntity<ItemView> item(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String ownerId, @PathVariable String sku) {
        return view(tenant(principal), administration.item(tenant(principal), ownerId, sku), HttpStatus.OK);
    }

    /** The item a scanned barcode names. */
    @GetMapping("/barcodes/{barcode}")
    @PreAuthorize(READ)
    public ResponseEntity<ItemView> barcode(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String barcode) {
        return view(tenant(principal), administration.itemByBarcode(tenant(principal), barcode), HttpStatus.OK);
    }

    @PostMapping("/items")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<ItemView> createItem(@AuthenticationPrincipal RollingstonePrincipal principal,
            @Valid @RequestBody CreateItem body) {
        return view(tenant(principal), administration.createItem(tenant(principal), body.item(), actor(principal)),
                HttpStatus.CREATED);
    }

    @PutMapping("/items/{ownerId}/{sku}")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<ItemView> updateItem(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String ownerId, @PathVariable String sku,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody UpdateItem body) {
        return view(tenant(principal), administration.updateItem(tenant(principal), ownerId, sku, ifMatch,
                body.description(), body.dimensionsOrNone(), body.palletOrNone(), body.barcodeList(), body.status(),
                actor(principal)), HttpStatus.OK);
    }

    /** Always a change request (202). */
    @PutMapping("/items/{ownerId}/{sku}/tracking")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<ChangeRequestView> proposeTracking(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String ownerId, @PathVariable String sku,
            @RequestHeader(name = "If-Match", required = false) String ifMatch, @Valid @RequestBody ChangeTracking body) {
        return view(administration.proposeTracking(tenant(principal), ownerId, sku, ifMatch,
                new Item.Tracking(body.lotTracked(), body.serialTracked()), body.reason(), actor(principal)),
                HttpStatus.ACCEPTED);
    }

    /** Always a change request (202). */
    @PutMapping("/items/{ownerId}/{sku}/uom-conversions")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<ChangeRequestView> proposeConversions(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String ownerId, @PathVariable String sku,
            @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ChangeConversions body) {
        return view(administration.proposeUomConversions(tenant(principal), ownerId, sku, ifMatch,
                body.conversionList(), body.reason(), actor(principal)), HttpStatus.ACCEPTED);
    }

    // Change requests

    /** Oldest first; PENDING unless a status is given: the approver's inbox. */
    @GetMapping("/change-requests")
    @PreAuthorize(REVIEW)
    public List<ChangeRequestView> changeRequests(@AuthenticationPrincipal RollingstonePrincipal principal,
            @RequestParam(defaultValue = "PENDING") ChangeStatus status,
            @RequestParam(required = false) TargetType targetType, @RequestParam(required = false) String targetId,
            @RequestParam(defaultValue = "100") int limit) {
        return approvals.requests(tenant(principal), status, targetType, targetId, limit(limit), policy.listFilter())
                .stream().map(ChangeRequestView::of).toList();
    }

    @GetMapping("/change-requests/{requestId}")
    @PreAuthorize(REVIEW)
    public ResponseEntity<ChangeRequestView> changeRequest(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String requestId) {
        return view(approvals.request(tenant(principal), requestId), HttpStatus.OK);
    }

    @PostMapping("/change-requests/{requestId}/approve")
    @PreAuthorize(APPROVE)
    public ResponseEntity<ChangeRequestView> approve(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String requestId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody(required = false) Reason body) {
        return view(approvals.approve(tenant(principal), requestId, ifMatch, body == null ? null : body.reason(),
                actor(principal)), HttpStatus.OK);
    }

    @PostMapping("/change-requests/{requestId}/reject")
    @PreAuthorize(APPROVE)
    public ResponseEntity<ChangeRequestView> reject(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String requestId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody Rejection body) {
        return view(approvals.reject(tenant(principal), requestId, ifMatch, body.reason(), actor(principal)),
                HttpStatus.OK);
    }

    @PostMapping("/change-requests/{requestId}/withdraw")
    @PreAuthorize(MAINTAIN)
    public ResponseEntity<ChangeRequestView> withdraw(@AuthenticationPrincipal RollingstonePrincipal principal,
            @PathVariable String requestId, @RequestHeader(name = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody(required = false) Reason body) {
        return view(approvals.withdraw(tenant(principal), requestId, ifMatch, body == null ? null : body.reason(),
                actor(principal)), HttpStatus.OK);
    }

    private ResponseEntity<?> statusChange(RollingstonePrincipal principal, String partnerId, String ifMatch,
            Status status, Reason body) {
        MasterDataAdministration.StatusChange change = administration.changeStatus(tenant(principal), partnerId,
                ifMatch, status, body == null ? null : body.reason(), actor(principal));
        return change.request() != null ? view(change.request(), HttpStatus.ACCEPTED)
                : view(tenant(principal), change.partner(), HttpStatus.OK);
    }

    private ResponseEntity<PartnerView> view(TenantKey tenant, Partner partner, HttpStatus status) {
        String pending = administration.pendingChange(tenant, TargetType.PARTNER, partner.partnerId()).orElse(null);
        return ResponseEntity.status(status).eTag(partner.etag()).cacheControl(CacheControl.noStore())
                .body(PartnerView.of(partner, pending));
    }

    private ResponseEntity<ItemView> view(TenantKey tenant, Item item, HttpStatus status) {
        String pending = administration.pendingChange(tenant, TargetType.ITEM, item.aggregateId()).orElse(null);
        return ResponseEntity.status(status).eTag(item.etag()).cacheControl(CacheControl.noStore())
                .body(ItemView.of(item, pending));
    }

    private static ResponseEntity<ChangeRequestView> view(ChangeRequest request, HttpStatus status) {
        return ResponseEntity.status(status).eTag(request.etag()).cacheControl(CacheControl.noStore())
                .body(ChangeRequestView.of(request));
    }

    private static int limit(int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw MasterDataProblems.invalid("limit is 1-" + MAX_PAGE + ".");
        }
        return limit;
    }

    private static Actor actor(RollingstonePrincipal principal) {
        return new Actor(principal.subject(), principal.actorType());
    }

    private static TenantKey tenant(RollingstonePrincipal principal) {
        return TenantKey.of(principal.tenantKey());
    }
}

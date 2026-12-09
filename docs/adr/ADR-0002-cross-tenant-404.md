# ADR-0002: Cross-tenant access is reported as 404

> **Status:** Accepted · **Date:** 2026-12-09 · **Product:** Rollingstone
> **Implements:** DEV-02 controls 1, 2 and 5; DEV-03; FEDRAMP §5 "sanitized errors", §8; WMS §14 "Isolation", §22 "no cross-tenant access"; docs/plan/PHASE-2-FOUNDATION.md §2.2, §5.2 AC5, AC13
> **Affects:** `rollingstone-tenant-starter` (`TenantGuard`, `TenantResourceNotFoundException`), every service API

## Context
- A caller holds a valid token from tenant B's realm and names a resource ID that belongs to tenant A.
- The API can answer **403** (the resource exists, you may not use it) or **404** (no such resource for you).
- A 403 tells tenant B that the ID exists in some other tenant. That is a small but real cross-tenant information leak,
  and IDs could be enumerated through it.
- The Phase 2 plan (§2.2) asked for the decision to be recorded, together with the Phase 2 finding on primary-key loads.

## Decision
1. **A resource owned by another tenant is reported exactly like a resource that does not exist: 404**, with the same
   problem+json body (`TenantResourceNotFoundException`). Nothing in the status, body, headers or timing class of the
   response depends on whether the ID exists in another tenant.
2. **403 is reserved for the caller's own tenant**: the token is valid but lacks the scope or role for the operation
   (`@PreAuthorize`, FEDRAMP §5). Authorization is evaluated before the lookup, so a 403 never depends on another
   tenant's data.
3. **Mutations change nothing** on a cross-tenant attempt. The `@CrossTenantTest` suite of every service asserts both the
   404 and the unchanged state (DEV-02 control 5).
4. **Primary-key loads are tenant-filtered.** Phase 2 tests (`TenantFilterIT`, and the inventory service's
   `CrossTenantIT.repositoriesNeverReturnAnotherTenantsRows`) show that with Hibernate 7's `@TenantId`, `findById` and
   `existsById` of another tenant's row return empty. Resource-level `TenantGuard` checks stay **mandatory anyway**
   (DEV-02 control 2): they are the second layer if a mapping or Hibernate version ever changes this behaviour.
5. Every denied or not-found access is still audited with the caller's own tenant (FEDRAMP §10). The audit record never
   names the other tenant.

## Consequences
- Clients cannot distinguish "deleted", "never existed" and "another tenant's". Support diagnostics use the audit trail,
  not the API response.
- Tests must assert 404 (not 403) for cross-tenant calls; the coverage gate fails a service whose endpoint, repository
  or `@TenantScopedSqlAccess` method has no such test.
- **Production:** unchanged; this is the production behaviour.

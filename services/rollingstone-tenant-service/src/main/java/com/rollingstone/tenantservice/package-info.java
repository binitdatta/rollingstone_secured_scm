/**
 * rollingstone-tenant-service (MAP row 1): tenants, tier, cell mapping, feature flags, the trusted-issuer registry, and
 * provisioning as a persisted step machine (decision D4). Platform endpoints accept only the platform realm's tokens;
 * the tenant endpoint only tenant tokens (DEV-12 point 2).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2, §3.1; WMS §02 "Control plane", §03, §14 "Provisioning",
 * "Isolation", §17, §19; FEDRAMP §3, §4 "Administration", §5, §8, §10; DEV-02, DEV-03, DEV-08, DEV-12.
 */
package com.rollingstone.tenantservice;

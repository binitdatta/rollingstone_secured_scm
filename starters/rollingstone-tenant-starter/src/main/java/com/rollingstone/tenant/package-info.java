/**
 * Rollingstone tenant starter: tenant context from the validated token only, the Hibernate tenant filter, resource-level
 * guards, explicit-tenant SQL paths and downstream scoping.
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §2.2; DEV-02 (controls 1-4, 6), DEV-03; FEDRAMP §8; WMS §14 "Isolation".
 */
package com.rollingstone.tenant;

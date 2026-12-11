/**
 * Authorization by facility, zone and owner scope, evaluated in-process from each service's own projection of the
 * access context's scope assignments (ADR-0006).
 *
 * <p>Implements: ADR-0006; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3; WMS §15; FEDRAMP §11 "Policy dimensions"; G8.
 */
package com.rollingstone.policy;

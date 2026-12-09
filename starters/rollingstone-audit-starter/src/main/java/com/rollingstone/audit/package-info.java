/**
 * Rollingstone audit starter: FEDRAMP §10 audit events written to a transactional outbox and relayed to
 * {@code rollingstone.audit.v1}, with failure alerting and log redaction.
 *
 * <p>Implements: FEDRAMP §10, §18; WMS §15 "Audit"; docs/plan/PHASE-2-FOUNDATION.md §2.4; CLAUDE.md "Centralized audit
 * logging".
 */
package com.rollingstone.audit;

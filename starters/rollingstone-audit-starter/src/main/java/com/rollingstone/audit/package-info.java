/**
 * Rollingstone audit starter: FEDRAMP §10 audit events written to a transactional outbox and relayed, with publisher
 * confirms, to the {@code rollingstone.audit} exchange of the audit-only {@code rollingstone-audit} RabbitMQ vhost
 * (ADR-0005), with failure alerting and log redaction.
 *
 * <p>Implements: FEDRAMP §10, §18; WMS §15 "Audit"; docs/plan/PHASE-2-FOUNDATION.md §2.4; ADR-0005; DEV-13; CLAUDE.md
 * "Centralized audit logging".
 */
package com.rollingstone.audit;

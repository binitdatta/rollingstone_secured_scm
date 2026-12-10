/**
 * Rollingstone messaging starter: domain events on RabbitMQ (ADR-0005).
 * <ul>
 * <li><b>Publishing</b> ({@code outbox}): events are written to the service's transactional outbox in the business
 * transaction and relayed to {@code rollingstone.<context>.events} with publisher confirms.</li>
 * <li><b>Consuming</b> ({@code inbox}): each received event is checked (exchange, publisher, tenant) before any work,
 * applied at most once through the inbox, and refused events go to the dead-letter queue with an audit event.</li>
 * <li><b>Projections</b> ({@code projection}): full-state "changed" events applied in aggregate-version order.</li>
 * </ul>
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.1; WMS §17 "Event envelope", "Reliability"; FEDRAMP §5
 * "Reusable Maven artifacts", §8 "Messaging"; ADR-0005; DEV-13.
 */
package com.rollingstone.messaging;

# ADR-0003: Provisional shared topic for inventory events

> **Superseded.** DEV-13 replaced Kafka with RabbitMQ. ADR-0005 now governs how inventory events are published:
> exchange `rollingstone.inventory.events`, routing key `<tenant>.<EventType>`. Points 3 to 6 below carry over
> unchanged in substance; points 1 and 2 (topic name, record key) no longer apply. Kept as a record of the decision.

> **Status:** Superseded by ADR-0005 on 2026-12-10 (DEV-13: RabbitMQ replaces Kafka) · **Date:** 2026-12-09 · **Product:** Rollingstone
> **Implements:** WMS §17 "Event envelope", "Reliability"; FEDRAMP §8 (tenant on every event), §12; docs/analysis/spec-gap-analysis.md C10; docs/plan/PHASE-2-FOUNDATION.md §0 (C10 note), §5.2 AC8, AC13
> **Affects:** `rollingstone-inventory-service` (`InventoryOutboxRelay`), future consumers of inventory events

## Context
- WMS §17 orders events per aggregate through partitioning, which implies shared topics. FEDRAMP §8 asks for
  tenant-scoped topics with ACLs. Gap **C10** leaves topic granularity open (shared topics with tenant validation on
  consumption, or per-tenant topics).
- Phase 2 must publish `InventoryReceived` and `InventoryAllocated` (AC8) before C10 is decided.

## Decision
1. Phase 2 publishes all inventory domain events to **one topic per environment: `rollingstone.inventory.events.v1`**.
2. The record **key is the aggregate ID** (balance or reservation), so each aggregate's events stay ordered.
3. The **tenant is in the WMS §17 envelope** of every event, taken from the validated token at write time. Consumers
   must validate it on consumption and apply it to every query, cache key and record they derive (FEDRAMP §8).
4. Events leave only through the transactional outbox (written in the business transaction) and are relayed at least
   once; consumers are idempotent on `eventId` (WMS §17).
5. The federal and commercial environments never share a cluster or topic (DEV-07).
6. **This is provisional.** When C10 is decided, a new ADR either confirms the shared topic (and adds consumer-side
   tenant validation as a tested control) or moves to per-tenant topics (`rollingstone.<tenant>.inventory.events.v1`
   with per-tenant ACLs). The `v1` suffix and the envelope's `schemaVersion` allow either migration.

## Consequences
- A consumer bug could mix tenants on a shared topic; this risk is accepted for the POC and listed under C10.
- **Production:** Kafka with TLS through BCJSSE, authenticated clients and topic ACLs per consuming service
  (FEDRAMP §12); the topic choice follows the C10 decision. **POC:** plaintext Testcontainers Kafka in tests; no Kafka in
  the local Compose stack (the relay is disabled there and events stay in the outbox).

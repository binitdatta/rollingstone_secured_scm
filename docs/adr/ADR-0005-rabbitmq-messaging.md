# ADR-0005: RabbitMQ messaging: topology, reliability and least privilege

> **Status:** Accepted · **Date:** 2026-12-10 · **Product:** Rollingstone · **Supersedes:** ADR-0003
> **Implements:** DEV-13; WMS §17 "Event envelope", "Reliability", "Saga"; FEDRAMP §7, §8 "Messaging", §10, §12 "Messaging"; DEV-07; docs/analysis/spec-gap-analysis.md C10, O5
> **Affects:** every service that publishes or consumes events; `rollingstone-audit-starter`; `rollingstone-tenant-test`; `infra/rabbitmq`; the local stacks

## Context
- DEV-13 replaces Kafka with **RabbitMQ 4.x** as the message broker. FEDRAMP §12 "Messaging" already names
  RabbitMQ ("Kafka/RabbitMQ TLS, authenticated clients and topic/queue permissions").
- WMS §17 asks for at-least-once delivery, idempotent consumers, a transactional outbox, ordering per aggregate,
  retry, dead letters and controlled replay. FEDRAMP §8 asks for tenant-scoped topics or queues with ACLs, and for
  the tenant to be validated on consumption. FEDRAMP §10 keeps audit events out of the operational log pipeline.
- Kafka gave Phase 2 ordering through partitions keyed by aggregate, replay through retained offsets, and compacted
  topics. RabbitMQ provides these differently, and has no log compaction. This ADR fixes how.

## Decision

### 1. Broker and client
- **RabbitMQ 4.4.x** on its latest patch (DEV-13), over **AMQP 0-9-1** with Spring AMQP (`spring-boot-starter-amqp`).
- Only **quorum queues** (replicated, durable) and **streams** (replicated, retained log). Classic queues are not used
  for business or audit data.
- One broker per environment. The federal and commercial environments never share a broker, vhost or credential (DEV-07).

### 2. Virtual hosts
| Vhost | Carries | Why separate |
|---|---|---|
| `rollingstone` | business events (WMS §17) | — |
| `rollingstone-audit` | audit events only | Audit never shares an exchange, queue or permission with business events (FEDRAMP §10) |

### 3. Exchanges, routing keys, streams and queues
- **One durable topic exchange per publishing context:** `rollingstone.<context>.events`, e.g.
  `rollingstone.inventory.events`. Only the owning service may write to it (DEV-08: one publisher per event).
- **Routing key `<tenant>.<EventType>`**, e.g. `tenant-a.InventoryAllocated`. Consumers can bind by event type, and
  per-tenant bindings are possible without changing publishers (C10, FEDRAMP §8).
- **A retained stream per context:** `rollingstone.<context>.events.stream`, bound with `#`. It is the replay log:
  a consumer rebuilds a projection by reading it from the first offset (WMS §17 "controlled replay"). Retention is
  7 days for transactional events. RabbitMQ has no log compaction, so the reference-data contexts (tenant, access,
  facility, master data) keep their streams **without an age limit** (decided 2026-12-10, Phase 3a D1): their events
  are full-state "changed" events (WMS §17 revision R6), and a new consumer replays the stream from the first offset.
  **Production:** once a stream's size makes a full replay slow, its owner adds a snapshot API and a size limit
  through an amendment to this ADR.
- **Consumer queues** (from Phase 3a): one quorum queue per consuming service and context,
  `rollingstone.<context>.events.<consumer>`, with:
  - `x-single-active-consumer: true`, so one instance consumes at a time and per-aggregate order is kept;
  - `x-delivery-limit`, so a poison message cannot loop forever;
  - a dead-letter exchange and queue `rollingstone.<context>.events.<consumer>.dead`, with `at-least-once` dead-lettering.
  
  The consumer acknowledges only after its inbox transaction commits. Duplicates are discarded by event ID. Before any
  work it checks the exchange, the publisher (`user_id`, section 4), the envelope's ID and type against the message
  properties, and that the envelope's tenant, the `tenant` header and the routing key agree and name a registered
  tenant (FEDRAMP §8 "validate tenant on consumption"). A message that fails a check is dead-lettered and audited.
  `rollingstone-messaging-starter` implements all of this.
- **Audit:** exchange `rollingstone.audit` (routing key = tenant, or `unauthenticated`) bound to the quorum queue
  `rollingstone.audit.archive`, read by `rollingstone-audit-service` (Phase 3b). It has no length limit, so audit
  events are never dropped. Dead letters go to `rollingstone.audit.dead`.

### 4. Publishing
- Only from a transactional outbox, written in the business transaction (WMS §17). Audit uses the audit outbox.
- Messages are **persistent** and **mandatory**, with **publisher confirms** (correlated). A row is marked published
  only when the broker **confirmed** the message **and did not return it** as unroutable. Anything else throws, the
  row stays in the outbox, the relay retries, and the failure counter and health indicator raise the alert.
- Properties: `message_id` = event ID, `type` = event type, `app_id` = service, `user_id` = the publishing broker
  user, `content_type` = JSON, headers `tenant`, `aggregate_id`, `schema_version`. The body is the WMS §17 envelope,
  unchanged.
- **`user_id` names the publisher, verified by the broker:** RabbitMQ refuses a message whose `user_id` differs from
  the authenticated user (`PRECONDITION_FAILED`). Consumers refuse any event whose `user_id` is not the owning
  service of its context (DEV-08), so even a user with write access to an exchange (the broker administrator)
  cannot pass off an event as another service's.
- **Order:** a relay publishes one tenant at a time, oldest first, waiting for each confirm, so an aggregate's
  events reach the broker in the order they were written.

### 5. Topology and least privilege
- **Services never declare topology.** Vhosts, exchanges, queues, bindings, users and permissions are defined in
  `infra/rabbitmq/definitions.json.tmpl`, loaded at broker boot (Compose, Testcontainers) or imported
  (`infra/local/native/setup.sh rabbitmq`). Production applies the same file through the deployment pipeline.
- **One broker user per service** (CLAUDE.md "Least-privilege service accounts"; FEDRAMP §8, §12):
  - `configure` is `^$`: no declarations;
  - `write` covers only its own exchange(s) and `rollingstone.audit`;
  - `read` covers only its own consumer queues, and the tenant stream `rollingstone.tenant.events.stream`, which every
    service replays to build its trusted-issuer allowlist (revision 2026-12-10, Phase 3a §2.2).
- Loading definitions at boot means the broker seeds **no `guest` user and no `/` vhost**.
- `BrokerTopologyIT` (every service user) and `BrokerPermissionsIT` (inventory, in depth) prove each refusal against
  the real broker; `BrokerTemplateTest` checks the file itself.

### 6. Ordering and scale
Single active consumer caps each consumer queue at one active instance. When a consumer needs parallelism, the
choice between the consistent-hash exchange and super streams (both partition by aggregate ID) is made in a new ADR.

## Consequences
- **Phase 2 changes:**
  - inventory events go to `rollingstone.inventory.events` (was the Kafka topic `rollingstone.inventory.events.v1`);
  - audit events go to `rollingstone.audit` in `rollingstone-audit` (was the topic `rollingstone.audit.v1`);
  - the relays run in the local stacks too, because both local stacks now include the broker.
- **Schema versioning** moves from the `.v1` topic suffix to the envelope's `schemaVersion` and the `schema_version` header.
- **C10 stays open:** shared exchange with tenant validation on consumption, or tenant-scoped vhosts/bindings. Routing
  keys already carry the tenant, so either choice is possible without changing publishers.
- **No compaction:** reference-data projections need a retention or snapshot decision per context (Phase 3a, D1).
- **Kafka later:** a Kafka use case may be added later through its own ADR (DEV-13).
- **POC (ADR-0001):** plaintext AMQP on localhost; generated passwords in git-ignored files.
- **Production:**
  - TLS 1.2/1.3 only, on port 5671. The broker's Erlang/OTP `crypto` is linked to a FIPS-validated OpenSSL 3
    provider; services connect through BCJSSE in approved-only mode (FEDRAMP §7).
  - The plaintext listener is disabled.
  - Credentials come from the secret manager, with x509 client certificates as an option.
  - There is no standing administrator: access is break-glass with JIT approval, and audited.
  - Quorum queues and streams run on three nodes.

## Revision log

| Date | Change |
|---|---|
| 2026-12-10 | Accepted. |
| 2026-12-10 | Section 3: reference-data streams keep events without an age limit (Phase 3a decision D1; WMS §17 revision R6). |
| 2026-12-10 | Section 5: every service user may read `rollingstone.tenant.events.stream`, to build its trusted-issuer allowlist (Phase 3a §2.2; DEV-03). |
| 2026-12-10 | Sections 3–5: `user_id` on every event and the consumer's checks before any work (Phase 3a section 1, `rollingstone-messaging-starter`). |

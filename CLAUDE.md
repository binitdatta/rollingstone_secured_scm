# Rollingstone

Rollingstone is a multi-tenant, FedRAMP-ready (Moderate-equivalent target) supply-chain SaaS platform
centred on warehouse management for multi-warehouse, omnichannel fulfillment with industrial automation.

## Platform
- **Spring Boot microservices**
  - **Wave planning**: WMS §07 (order intake, waveless), §08 (planning steps 01–15, templates)
  - **Execution**: WMS §09 (release, state model, compensation), §10 (tasks/picking), §11 (pack/ship/returns), §12 (MHE)
  - **Monitoring**: WMS §23 (control tower, KPIs), §21 (observability). Scope still open: see gap G4.
  - Inventory (§06), inbound (§05) and master data (§04) have no owning service yet (G5). Never write
    another domain's tables. Cross-domain reads use events or projections (WMS §03, §18).
- **Python Flask agentic chatbots**: conversational assistants with authorized read/diagnostic tools.
  Proposed actions go through deterministic validation and approval (WMS §23 "AI assistant"; FEDRAMP §6, §18).
  Flask never writes business state directly. It calls the Spring APIs.
- **AI employees**: autonomous agents doing warehouse work as non-human principals, through the same
  APIs, policies and audit trail as humans. Neither spec defines them yet (G1), so raise a spec gap
  before building new AI-employee capability.

## Source of truth
- `docs/specs/*.md` are authoritative: `WMS_SaaS_Architecture_and_Design.md` (cite as **WMS §NN**)
  and `FedRAMP_Supply_Chain_SaaS_Architecture.md` (cite as **FEDRAMP §N**). The PDFs are archive copies.
- **Every change cites the section(s) it implements**, e.g. `Implements: WMS §09 "State model"; FEDRAMP §10 "Event schema"`.
  Cite in the commit message, in the PR description, and in the header of new modules and ADRs.
- If no section covers a change, or the sections conflict, stop and ask. Never resolve it by assumption.
  Known conflicts and gaps are in `docs/analysis/spec-gap-analysis.md` (IDs C*, G*). Reference the ID.
- Specs change only through an explicit edit to `docs/specs/*.md` with a revision note.

## Stack rules
- Java 21, **Spring Boot 3.5.9**, pinned through the BOM with no other Boot version. Spring Security
  resource server. No Quarkus or other frameworks without an ADR (C7).
- **Keycloak 26**. Human/public clients (Angular, Android RF, chatbot UI) use Authorization Code + **PKCE (S256)**.
  Implicit and password grants are disabled, and so are offline tokens and self-registration by default.
  Workloads use client credentials with private_key_jwt or mTLS (FEDRAMP §4, WMS §15).
- **MySQL 8** for authoritative transactional state, one schema per service (WMS §18). Tenant isolation
  is enforced in the application because MySQL has no RLS (FEDRAMP §8, C1). No cross-service foreign keys.
- Kafka (transactional outbox, idempotent consumers, WMS §17), Redis (never the correctness mechanism,
  WMS §06), Temporal (WMS §20).
- Python Flask behind Gunicorn, never in debug mode (FEDRAMP §6).
- **Brand: "Rollingstone" everywhere.** UI text and docs use `Rollingstone`. Identifiers use `rollingstone`:
  Java `com.rollingstone.*`, Maven `rollingstone-*-starter`, Python `rollingstone_*`
  (FEDRAMP §6 `platform_*` becomes `rollingstone_*`), Keycloak realms/clients `rollingstone-*`,
  and k8s namespaces `rollingstone-*`. Never "Rolling Stone", "RollingStone" or a generic "WMS"/"platform" product name.

## FedRAMP rules (non-negotiable)
- **FIPS-validated crypto only** (FEDRAMP §7): FIPS 140-3 validated modules in approved mode.
  - Java uses a validated JCE provider such as BC-FIPS. Python, MySQL and Redis use a validated OpenSSL 3 FIPS provider.
    Keycloak runs in FIPS mode (strict mode alone is not enough).
  - No MD5/SHA-1 for security purposes and no bcrypt/scrypt/argon2. Use PBKDF2 for any password hashing (FEDRAMP §4).
  - Any new crypto use updates the cryptographic inventory (FEDRAMP §7 "Inventory", §21).
- **Centralized audit logging** (FEDRAMP §10, WMS §15):
  - Every service emits audit events through the shared Rollingstone audit starter/package to the central pipeline.
  - Fields: event ID, UTC timestamp, tenant, subject, client, actor type (human/service/AI), device,
    service, event type, action, resource, authorization decision, policy version, outcome, source IP,
    correlation ID, auth method.
  - Never log tokens, passwords, secrets or unnecessary PII.
  - AI components also record model, tool and action (FEDRAMP §18).
  - An audit failure raises an alert. It is never silently dropped.
- **No secrets in code**:
  - No credentials, keys, tokens or passworded connection strings in source, config, tests, Dockerfiles,
    Helm values or notebooks. Use an external secret manager with workload identity (FEDRAMP §9).
  - Gitleaks runs in CI (FEDRAMP §13). Test fixtures use obviously fake, generated values.
- **Least-privilege service accounts**: every service, chatbot and AI employee has its own Keycloak client,
  k8s service account and MySQL user, scoped to its own schema and audience.
  - No shared or admin/root runtime accounts.
  - Deny by default; `@PreAuthorize` plus resource-level tenant checks (FEDRAMP §5, §9, §12).
  - Scheduled jobs never persist human tokens (FEDRAMP §12).
- **Tenant context** comes from the validated token only, never from `X-Tenant-ID` (FEDRAMP §8). It is applied to
  every query, cache key, topic, object path and log record (WMS §14 "Isolation").
- **AI separation of duties**: agents cannot approve their own proposals. High-risk actions need human approval
  (WMS §15 "Separation of duties", FEDRAMP §18 "Execution").

## Domain invariants (WMS)
- No over-allocation. Reservations use atomic conditional updates with idempotency keys (§06).
- The append-only ledger and the balance update happen in one local transaction (§06).
- Wave and task state machines follow §09 and §10 exactly. Use optimistic concurrency/If-Match on mutable APIs (§19).
- Equipment acknowledgement ≠ physical completion. Reconcile before retrying (§12, §17).

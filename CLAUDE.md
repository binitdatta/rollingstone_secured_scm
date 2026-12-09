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
- `docs/specs/DEVIATIONS.md` (cite as **DEV-NN**) records Rollingstone deviations and binding decisions.
  Where it conflicts with spec text, **DEVIATIONS.md wins**. Cite the DEV ID together with the spec section,
  e.g. `Implements: WMS §14 "Isolation"; DEV-02`.
- **Every change cites the section(s) it implements**, e.g. `Implements: WMS §09 "State model"; FEDRAMP §10 "Event schema"`.
  Cite in the commit message, in the PR description, and in the header of new modules and ADRs.
- If no section covers a change, or the sections conflict, stop and ask. Never resolve it by assumption.
  Known conflicts and gaps are in `docs/analysis/spec-gap-analysis.md` (IDs C*, G*). Reference the ID.
- Specs change only through an explicit edit to `docs/specs/*.md` with a revision note.

## Stack rules
- **Versions (DEV-01)**:
  - **Java 25 LTS**, conditionally. It holds only if the tested configurations on the BC-FIPS CMVP certificate
    #4743 include Java 25. Otherwise use the newest Java LTS listed on that certificate (Boot 4.1 supports Java 17+).
    Treat the Java version as provisional until G18 is closed.
  - **Spring Boot 4.1.x** (Spring Framework 7, Spring Security 7) on the latest 4.1 patch, pinned through the BOM.
    No other Boot line is allowed.
  - **MySQL 8.4 LTS**.
  - **Keycloak 26.x** on the latest patch.
  - Spring Security runs as the resource server. No Quarkus or other frameworks without an ADR (C7).
- **Keycloak topology (DEV-03)**:
  - The federal environment has its own separate Keycloak deployment.
  - **One realm per tenant** (`rollingstone-<tenant-key>`).
  - Services validate tokens with Spring Security's multi-issuer `AuthenticationManagerResolver`, which accepts
    only issuers on the tenant-registry allowlist. Tokens from unknown issuers are rejected before any JWKS fetch.
- **Human and public clients** (Angular, Android RF, chatbot UI) use Authorization Code + **PKCE (S256)**.
  Implicit and password grants are disabled, and so are offline tokens and self-registration (FEDRAMP §4, WMS §15).
- **Machine-to-machine (DEV-04)**:
  - Client credentials with **`private_key_jwt`**. Edge gateways also use **mTLS**.
  - **No shared client secrets**: `client_secret_*` authentication is disabled.
  - Signing keys live in the secret manager/KMS.
- **Sessions (DEV-06)**:
  - Access tokens last 5 min. SSO idle is 15 min and the maximum is 8 h, for every client, RF included.
  - RF devices re-authenticate quickly with **badge + PIN**. The PIN is hashed with PBKDF2 and subject to
    FEDRAMP §4 lockout.
  - Badge + PIN counts as **MFA only with a cryptographic badge** (PIV/PIV-I smart card or FIDO2 card).
  - Barcode or plain RFID badges are a single factor: never record or treat them as MFA in code or in the audit
    auth method. Floor-worker MFA stays open (C5).
- **RF offline (DEV-05)**:
  - Offline tokens stay disabled. Devices queue only previously delegated work, locally (WMS §13, §21).
  - On reconnect, the worker re-authenticates and the device gets **DPoP** sender-constrained tokens.
  - The server re-authorizes every replayed transaction.
- **MySQL 8.4 LTS** holds authoritative transactional state, with one schema per service (WMS §18) and
  no cross-service foreign keys.
- **Tenant isolation (DEV-02)**: MySQL has no RLS, so isolation is enforced in the application. Every rule below is mandatory:
  - The Hibernate tenant filter is on for every session.
  - Resource-level tenant checks run before an entity is returned or changed.
  - Native SQL, JDBC and bulk paths carry an explicit tenant predicate.
  - Every repository and every endpoint has **cross-tenant negative tests**. CI fails without them.
- Kafka (transactional outbox, idempotent consumers, WMS §17), Redis (never the correctness mechanism,
  WMS §06), Temporal (WMS §20).
- Python Flask behind Gunicorn, never in debug mode (FEDRAMP §6).
- **Brand: "Rollingstone" everywhere.** UI text and docs use `Rollingstone`. Identifiers use `rollingstone`:
  Java `com.rollingstone.*`, Maven `rollingstone-*-starter`, Python `rollingstone_*`
  (FEDRAMP §6 `platform_*` becomes `rollingstone_*`), Keycloak realms/clients `rollingstone-*`,
  and k8s namespaces `rollingstone-*`. Never "Rolling Stone", "RollingStone" or a generic "WMS"/"platform" product name.

## FedRAMP rules (non-negotiable)
- **FIPS-validated crypto only** (FEDRAMP §7): FIPS 140-3 validated modules in approved mode.
  - Java uses the BC-FIPS validated JCE provider. The Java runtime must appear in the tested configurations on
    CMVP certificate #4743 (DEV-01, G18).
    Python, MySQL and Redis use a validated OpenSSL 3 FIPS provider.
    Keycloak runs in FIPS mode (strict mode alone is not enough) on the JDK that Keycloak supports for FIPS.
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
- **Tenant context** comes from the validated token only: the realm of the validated issuer (DEV-03).
  It never comes from `X-Tenant-ID`, path/query parameters or request bodies (FEDRAMP §8). It is applied to
  every query, cache key, topic, object path and log record (WMS §14 "Isolation").
- **AI separation of duties**: agents cannot approve their own proposals. High-risk actions need human approval
  (WMS §15 "Separation of duties", FEDRAMP §18 "Execution").

## Domain invariants (WMS)
- No over-allocation. Reservations use atomic conditional updates with idempotency keys (§06).
- The append-only ledger and the balance update happen in one local transaction (§06).
- Wave and task state machines follow §09 and §10 exactly. Use optimistic concurrency/If-Match on mutable APIs (§19).
- Equipment acknowledgement ≠ physical completion. Reconcile before retrying (§12, §17).

# Rollingstone Phase 2: Engineering foundation and first vertical slice

> **Product:** Rollingstone · **Status:** Proposed plan, awaiting approval. No code is written until it is approved. · **Date:** 2026-12-09
> **Implements:** DEV-01, DEV-02, DEV-03, DEV-04, DEV-08, DEV-09; WMS §06, §14, §15, §16, §17, §19, §22; FEDRAMP §4, §5, §7, §8, §10, §13, §14
> **Inputs:** `docs/specs/*.md` (WMS, FEDRAMP, `DEVIATIONS.md`, `SERVICE_MAP.md`) and `docs/analysis/spec-gap-analysis.md`

Phase 2 builds the foundation every later service reuses, and proves it end to end with one vertical slice. It covers:
- the monorepo
- the shared Spring Boot starters
- the Keycloak realm design
- the local development stack
- the GitLab CI pipeline

**Decisions this plan is built on:**
- **Service.** The first slice is the **inventory reservation slice**, built in **`rollingstone-inventory-service`** (MAP `rollingstone-inventory-service`, row 8). Reservations, balances and the ledger stay in one service, because WMS §06 requires the ledger and balance updates to happen in one local transaction.
- **CI platform.** The pipeline targets **GitLab CI**. Under DEV-07, the federal environment runs a self-managed GitLab inside the boundary, with self-hosted runners and its own registry.

---

## 0. Entry conditions

These items must be settled, or explicitly scoped, before or during Phase 2.

| Item | What is needed | When | Effect on Phase 2 |
|---|---|---|---|
| **G18**: Java version | Check whether the tested configurations on **BC-FIPS CMVP certificate #4743** include Java 25 (DEV-01). Record the result in the cryptographic inventory. | Before the first build | The Java version comes from a single Maven property, `java.release`. If Java 25 is not listed, it is set to the newest LTS on the certificate. Nothing else changes. |
| Keycloak 26.x checks (Verify) | On the pinned 26.x patch, confirm: (a) MySQL 8.4 is supported as Keycloak's database; (b) the DPoP-bound access token client setting (DEV-05); (c) FIPS strict mode with BC-FIPS (FEDRAMP §7 "Keycloak"). | Before the realm template is finalized | If (a) fails, Keycloak's own database needs a separate decision. (b) affects only the RF client, which is not built in this phase. |
| **G15**: workload realm | Decide which realm issues workload (machine-to-machine) tokens under realm-per-tenant (DEV-03, DEV-04). | **Before the first service-to-service call** (Phase 3) | The slice makes no service-to-service calls. Its machine clients exist only in test realms. |
| **C10**: topic granularity | Shared topics with tenant validation on consumption, or per-tenant topics. | Before the first Kafka consumer (Phase 3) | Phase 2 publishes to one shared per-environment topic, `rollingstone.inventory.events.v1`, with the tenant in the event envelope (WMS §17). This is **provisional** and recorded in an ADR. |

---

## 1. Monorepo layout

```
/ (repo root)
├── pom.xml                          rollingstone-build: Maven aggregator
├── platform/
│   ├── rollingstone-bom/            imports spring-boot-dependencies 4.1.x; pins BC-FIPS, BCJSSE,
│   │                                Testcontainers, ArchUnit, Flyway, MySQL Connector/J
│   └── rollingstone-parent/         plugin management: compiler (release = ${java.release}),
│                                    Enforcer, Surefire/Failsafe, CycloneDX, SpotBugs, Jib
├── starters/
│   ├── rollingstone-security-starter/
│   ├── rollingstone-tenant-starter/
│   ├── rollingstone-tenant-test/    cross-tenant test kit (test scope only)
│   └── rollingstone-audit-starter/
├── services/
│   └── rollingstone-inventory-service/
├── agents/                          Python area: uv workspace (pyproject.toml, uv.lock)
│   ├── packages/
│   │   ├── rollingstone_security/   FEDRAMP §6 platform_security, renamed per C14
│   │   ├── rollingstone_tenant/
│   │   └── rollingstone_audit/
│   └── apps/
│       └── rollingstone_chatbot/    reserved: no features until G2/G19 are closed (DEV-11)
├── infra/
│   ├── local/                       compose.yaml, bootstrap script, MySQL init SQL
│   └── keycloak/                    realm template, render script, Containerfile (FIPS image)
├── ci/                              GitLab CI job templates
├── .gitlab-ci.yml
├── .gitleaks.toml
├── security/exceptions.yaml         approved, time-boxed scan exceptions (FEDRAMP §14)
└── docs/                            specs/, analysis/, plan/, adr/
```

**Rules:**
- **Naming.** The Maven `groupId` is `com.rollingstone`, artifacts are named `rollingstone-*`, and Java packages are `com.rollingstone.<module>`. Python packages are named `rollingstone_*` (CLAUDE.md brand rule).
- **Dependencies.**
  - Services depend only on starters and the BOM, never on other services (DEV-08).
  - Starters never depend on services.
- **The Maven Enforcer plugin blocks:**
  - any Spring Boot line other than 4.1.x (DEV-01)
  - any `io.quarkus` artifact (DEV-09)
  - bcrypt, scrypt and argon2 libraries (FEDRAMP §4 "Passwords")
- **ArchUnit rules** shipped with the starters block:
  - use of non-FIPS password encoders
  - direct use of `java.security.MessageDigest` with MD5 or SHA-1
  - handler methods without `@PreAuthorize`
- **Python.**
  - It runs under Gunicorn and never in debug mode.
  - It is checked with Ruff, Bandit, pytest and pip-audit (FEDRAMP §6 "Runtime", "Testing").
  - In Phase 2 the Python area holds the workspace and a CI job, so the pipeline path exists. Package behavior arrives with the agent work (G1, G2, G19).
- **Module headers.** Every module's README and main package-info file carry an `Implements:` line (CLAUDE.md).

---

## 2. Shared starters (FEDRAMP §5 "Reusable Maven artifacts")

### 2.1 `rollingstone-security-starter`
*Implements: DEV-03, DEV-04; FEDRAMP §5 "Token validation", "Authorization", "Web/API hardening"; FEDRAMP §7*

**Multi-issuer token validation (DEV-03):**
- A Spring Security multi-issuer `AuthenticationManagerResolver` is backed by a `TrustedIssuerRegistry` port.
  - In Phase 2 the registry is filled from per-environment configuration that lists issuer URLs: `https://<keycloak>/realms/rollingstone-<tenant-key>`.
  - From Phase 3, `rollingstone-tenant-service` fills it.
- **Unknown issuers** are rejected with 401 **before any discovery or JWKS request**, so the service never contacts an untrusted host.
- **Per-issuer decoders** are cached. Each decoder checks:
  - the signature, with allowed algorithms RS256 and PS256
  - `exp` and `nbf`, with a small clock-skew allowance
  - that `aud` contains this service's audience client (`rollingstone-<service>`)
  - that the `tenant` claim equals the realm's tenant key
- **`RollingstonePrincipal`** carries subject, tenant key, client ID (`azp`), actor type (`human` / `service` / `ai`), realm roles (mapped to `ROLE_*`) and scopes (mapped to `SCOPE_*`).
- **DPoP-bound tokens** (`cnf.jkt`) are validated when present. A per-audience setting can require them, which is how RF clients will use them (DEV-05). Requiring DPoP is switched on with the RF slice.

**Deny by default (FEDRAMP §5):**
- Every request must be authenticated.
- Method security is on, and an ArchUnit rule requires `@PreAuthorize` on every handler method.
- Errors are sanitized RFC 9457 problem+json responses, with no stack traces or internal identifiers.
- CORS uses an explicit allowlist, and HSTS is on.
- CSRF protection is on for browser sessions only. Resource servers are stateless.
- Actuator is on a separate, private management port, exposing only health and metrics.

**Outbound machine calls (DEV-04):**
- An `OAuth2AuthorizedClientManager` uses the client-credentials grant with **`private_key_jwt`** client authentication.
- The signing key is read from a file mounted by the secret manager under workload identity. It never appears in configuration, and no client secret is ever used.
- Not exercised by the slice (G15), but built and unit-tested.

**FIPS bootstrap (DEV-01; FEDRAMP §7):**
- The BC-FIPS and BCJSSE providers are registered at highest priority in approved-only mode (`org.bouncycastle.fips.approved_only=true`).
- Startup fails if approved-only mode is not active.
- A cryptographic-inventory entry (module, version, certificate #4743, mode, algorithms in use) is generated from configuration at build time (FEDRAMP §7 "Inventory", §21).
- In Phase 3 this moves into its own `rollingstone-crypto-starter`, following the FEDRAMP §5 artifact list.

### 2.2 `rollingstone-tenant-starter`
*Implements: DEV-02 (controls 1–4, 6); FEDRAMP §8; WMS §14 "Isolation", §18*

- **`TenantContext`.**
  - It comes **only** from the validated `RollingstonePrincipal`, never from `X-Tenant-ID`, path or query parameters, or request bodies (FEDRAMP §8).
  - With no tenant, it **fails closed**: the request is rejected, never processed tenant-less.
- **Hibernate tenant filter (DEV-02 control 1).**
  - Tenant-owned entities extend a `TenantScopedEntity` mapped superclass, whose `tenant_id` column is marked with Hibernate's `@TenantId`.
  - A `CurrentTenantIdentifierResolver` reads `TenantContext`. Hibernate then sets the tenant on insert and adds the tenant predicate to queries.
  - Business code cannot disable this or override the value.
  - Phase 2 tests establish whether it also covers primary-key loads. Resource-level checks are mandatory either way.
- **Resource-level checks (DEV-02 control 2).**
  - A `TenantGuard` bean is used in `@PostAuthorize` on reads. Explicit guard calls run before every mutation.
  - A tenant mismatch is reported as **404**, so callers cannot learn whether another tenant's resource exists (ADR).
- **Paths the filter does not cover (DEV-02 control 3).**
  - Native SQL, `JdbcTemplate` and bulk JPQL updates are allowed only in classes annotated `@TenantScopedSqlAccess`.
  - ArchUnit fails the build on any such use outside an annotated class.
  - Every method in an annotated class must take the tenant as an explicit parameter and have a cross-tenant test.
- **Downstream scoping (DEV-02 control 6).**
  - Tenant and correlation ID go into the logging MDC.
  - Helper methods build tenant-prefixed cache keys and object-storage paths. Raw keys are blocked by ArchUnit where these helpers apply.

### 2.3 `rollingstone-tenant-test` (cross-tenant test kit)
*Implements: DEV-02 control 5; FEDRAMP §8 "Higher risk", §14 "Assessment", §19 "Operational evidence"*

- **Test environment.**
  - A JUnit 5 extension starts **MySQL 8.4** and **Keycloak 26** with Testcontainers.
  - Keycloak gets two realms rendered from the template: `rollingstone-tenant-a` and `rollingstone-tenant-b`.
- **Token factory.** It issues real tokens for test users (by role) and for test machine clients (by scope, using `private_key_jwt` with generated, obviously fake keys) in either realm.
- **`@CrossTenantTest`.**
  - For each endpoint, it creates a resource as tenant A, then calls with a tenant-B token, expecting **404** on reads and mutations, and checks that nothing changed.
  - It also runs repository-level tests that load tenant-A rows inside a tenant-B context.
- **Coverage gate.**
  - A test enumerates every request handler and every `JpaRepository` bean, and **fails the build** if any lacks a matching cross-tenant test.
  - This is the CI rule in DEV-02 control 5.

### 2.4 `rollingstone-audit-starter`
*Implements: FEDRAMP §10; WMS §15 "Audit"; CLAUDE.md "Centralized audit logging"*

- **`AuditEvent` fields:** event ID, UTC timestamp, tenant, subject, client, actor type (human/service/AI), device, service, event type, action, resource, authorization decision, policy version, outcome, source IP, correlation ID, auth method. AI components add model, tool and action later (FEDRAMP §18).
- **Captured automatically:**
  - authentication success and failure, from Spring Security events
  - authorization denials, from the authorization event publisher
  - domain actions marked `@Audited(action, resource)`
- **Transport.**
  - Events are written to an `audit_outbox` table in the service schema, **in the same transaction** as the business change. If the audit write fails, the transaction fails.
  - A relay publishes them to the audit topic (`rollingstone.audit.v1`), from which `rollingstone-audit-service` (MAP row 24, Phase 3) builds the protected archive.
  - Audit events never travel through the operational log pipeline.
- **Never silently dropped.**
  - When the relay fails, or the outbox backlog grows older than a threshold, health reports DOWN and the metric `rollingstone_audit_relay_failures_total` increases.
  - Alerting is wired to both signals.
- **Redaction.**
  - A log converter masks bearer tokens, `Authorization` headers and known secret patterns.
  - A test captures all log output during the integration suite and fails on any JWT- or secret-shaped string.

---

## 3. Keycloak 26 federal realm design
*Implements: DEV-03, DEV-06, DEV-10; FEDRAMP §4; WMS §15, §16*

### 3.1 Deployment
- **Separate deployment.** The federal Keycloak is its own deployment in the federal environment (DEV-03, DEV-07), with its own database, keys, logs and backups.
- **FIPS.** It runs in **FIPS strict mode**, using an image built from `infra/keycloak/Containerfile` that adds the BC-FIPS libraries (FEDRAMP §7 "Keycloak").
- **Database.** MySQL 8.4, subject to the §0 Verify item.
- **Exposure.**
  - Only the public federation and login endpoints sit behind the perimeter (DEV-10).
  - The admin console and Admin API stay on the private admin plane (FEDRAMP §4 "Administration").
  - The `master` realm is reserved for break-glass administration, with WebAuthn and audit.

### 3.2 Realm template `rollingstone-<tenant-key>`
- **Template and provisioning.**
  - One versioned JSON template with placeholders (tenant key, redirect URIs, IdP settings) lives in `infra/keycloak/`.
  - A render script produces concrete realms for local development and tests, and they are imported at Keycloak start.
  - In production, `rollingstone-tenant-service` provisions realms through the Admin API (Phase 3+; WMS §14 "Provisioning").

| Setting | Value | Source |
|---|---|---|
| Access token lifespan | 5 min | DEV-06; FEDRAMP §4 "Session baseline" |
| SSO session idle / max | 15 min / 8 h | DEV-06 |
| Refresh tokens | Revoked on use, with no reuse allowed | FEDRAMP §4 "Session baseline" |
| Offline tokens | `offline_access` removed from default roles; offline scope not granted | DEV-05; FEDRAMP §4 "Account lifecycle" |
| Registration, implicit flow, direct access grants | Disabled | FEDRAMP §4 "OAuth2", "Account lifecycle" |
| Brute-force detection | 3 failures, 15-min temporary lockout | FEDRAMP §4 "Account baseline" |
| Password hashing | PBKDF2-SHA512; length and history are agency parameters | FEDRAMP §4 "Passwords" |
| Signing keys | RS256, RSA ≥ 3072 bits; rotation recorded in the crypto inventory | FEDRAMP §7 |
| Inactive accounts (35 days) | Not native to Keycloak; a scheduled job will do it, with supervisor re-enable (C13) | FEDRAMP §4 "Account baseline" |
| Privileged roles | WebAuthn required | FEDRAMP §4 "Administration"; WMS §15 "Human access" |
| Agency users | PIV/CAC through federation with the agency IdP, configured in that agency's realm | FEDRAMP §4 "Federation"; DEV-10 |

### 3.3 Clients per tenant realm

| Client | Type | Settings | Phase 2 |
|---|---|---|---|
| `rollingstone-web` | Public | Authorization Code + PKCE (S256) required; exact redirect URIs and web origins | Template only |
| `rollingstone-rf` | Public | PKCE (S256); DPoP-bound tokens (DEV-05); badge + PIN authenticator later (DEV-06, G17) | Template only |
| `rollingstone-chatbot-ui` | Public | PKCE (S256); **disabled** until G2/G19 close (DEV-11) | Template only, disabled |
| `rollingstone-inventory-service` | Audience only | No login flows; becomes the token audience through client-scope mappers | **Used** |
| `rollingstone-<workload>-client` | Confidential | Service account; client authenticator **Signed JWT (`private_key_jwt`)** only; no client secret (DEV-04); final realm placement under G15 | Test realms only |

**Client scopes for the slice:** `inventory.read`, `inventory.receive` and `inventory.reserve`. Each adds the audience `rollingstone-inventory-service` through an audience mapper.

### 3.4 Roles and claims
- **Realm roles** from WMS §16:
  - `tenant-administrator`, `network-director`
  - `wave-planner`, `wave-approver`
  - `inbound-supervisor`, `outbound-supervisor`
  - `picker`, `packer`, `receiver`, `forklift-operator`
  - `inventory-controller`, `quality-inspector`
  - `equipment-engineer`, `auditor`
- **Integration clients.** WMS §16 "integration client" is a confidential client with scopes, not a human role.
- **What Keycloak does not hold:**
  - Separation of duties, such as "no self-approval" (WMS §15, §16), is enforced by the owning service.
  - Facility, zone and owner scopes live in `rollingstone-access-service` (MAP row 2; G8), not in the token.
  - Phase 2 checks tenant, role and scope only, and says so in its tests.
- **Mappers:**
  - `tenant` is a hardcoded claim equal to the realm's tenant key. DEV-03 cross-checks it against the issuer.
  - `actor_type` is `human` on user-facing clients, `service` for service accounts, and `ai` from a client attribute (FEDRAMP §10, §18).

---

## 4. Local development stack and CI pipeline

### 4.1 Local stack (`infra/local/compose.yaml`; works with Docker or Podman)

| Component | Setup |
|---|---|
| MySQL 8.4 | Image pinned by digest. Init SQL creates schema `rollingstone_inventory` with a **runtime user** (DML only on that schema) and a **migration user** (Flyway DDL). It also creates a separate `keycloak` schema and user (DEV-02 control 4; CLAUDE.md least privilege). |
| Keycloak 26.x | Image pinned by digest, backed by MySQL; imports the rendered `rollingstone-tenant-a` and `rollingstone-tenant-b` realms. **Runs in non-FIPS mode locally.** This is a documented local-only exception; CI integration tests use the FIPS image. |
| Credentials | A bootstrap script generates local database passwords and the `private_key_jwt` test key pairs into a git-ignored `.env.local`. Nothing secret is committed, and gitleaks runs on every change (FEDRAMP §9, §13). |
| Kafka | Not in the local stack. Integration tests start it with Testcontainers. |

The developer workflow is three commands: bring the stack up, run `./mvnw verify`, and run the service with the `local` profile.

### 4.2 GitLab CI (`.gitlab-ci.yml`, templates in `ci/`)
**Two GitLab instances, one pipeline definition.**
- The commercial GitLab and the **self-managed federal GitLab** inside the boundary run the same pipeline definition.
- The federal instance has self-hosted runners and its own registry and signing keys (DEV-07).
- Deploy jobs are defined per environment and are out of scope for Phase 2.

| Stage | Jobs | Gate | Source |
|---|---|---|---|
| validate | `gitleaks` (whole history on merge requests); `spec-citation-check` (every commit message has an `Implements:` line); Maven Enforcer | Any finding fails | FEDRAMP §13; CLAUDE.md |
| build | `./mvnw verify -DskipITs` (compile, unit tests, ArchUnit); `uv sync`, Ruff, Bandit and pytest for `agents/` | Any failure | FEDRAMP §5 "Enforcement", §6 |
| integration | Failsafe with Testcontainers: MySQL 8.4, **FIPS-mode** Keycloak 26, Kafka; cross-tenant suite and coverage gate; log-redaction scan | Missing cross-tenant coverage or any leak fails | DEV-02; FEDRAMP §8, §19 |
| sast | Semgrep; SpotBugs | High findings fail unless an approved exception exists | FEDRAMP §13 "Scanning" |
| sca + sbom | CycloneDX SBOM for Maven, cyclonedx-py for Python; Grype on the SBOMs; OWASP Dependency-Check; pip-audit | Critical or high with an available fix fails, unless listed in `security/exceptions.yaml` with owner and expiry | FEDRAMP §13 "Artifacts", §14 "Remediation" |
| package | Jib image on a pinned FIPS-enabled JRE base image; Trivy image scan; SBOM attached; Cosign signature with a KMS-held key (federal pipeline) | Unsigned or failing images are never pushed | FEDRAMP §9, §13 |

**Repository settings:** protected default branch, required review, and signed commits (FEDRAMP §13 "Source and build").

---

## 5. Walking skeleton: the inventory reservation slice
*Service: `rollingstone-inventory-service` (MAP row 8). Implements: WMS §06, §09 16 and "Compensation", §17, §19, §22; DEV-02, DEV-03*

### 5.1 Scope
**Schema `rollingstone_inventory`** (Flyway migrations, run as the migration user):

| Table | Contents |
|---|---|
| `inventory_balance` | Tenant-aware unique key on tenant, warehouse, owner, SKU, location, LPN, lot, disposition and UOM; `on_hand`, `reserved`, `version` (WMS §06 "Balance identity", "Quantity model"; §18) |
| `inventory_transaction` | Append-only ledger: source, destination, quantity, actor/device, reason, timestamp, originating reference (WMS §06 "Movement"). No foreign keys, so it can be partitioned later (C1). |
| `reservation` | Reservation ID, balance reference, quantity, status, demand reference, `version`; unique on `(tenant_id, idempotency_key)` (WMS §06 "Reservation") |
| `outbox` | Domain events with the WMS §17 envelope |
| `audit_outbox` | Audit events (§2.4) |

**API** (versioned; problem+json errors; `Idempotency-Key` on every POST; ETag and If-Match on mutable resources; WMS §19 "Request controls", "Concurrency"):

| Endpoint | Allowed caller | Behavior |
|---|---|---|
| `POST /v1/inventory/receipts` | Machine scope `inventory.receive` (stands in for `rollingstone-inbound-service`) | Appends a ledger row and updates the balance **in one local transaction**. Writes `InventoryReceived` to the outbox. |
| `GET /v1/inventory/availability` | Scope `inventory.read`, or roles `inventory-controller`, `network-director`, `inbound-supervisor`, `outbound-supervisor` | Available quantity = on-hand − reserved, for the caller's tenant only |
| `POST /v1/inventory/reservations` | Scope `inventory.reserve` (stands in for `rollingstone-wave-planning-service`, WMS §09 16) | **Atomic conditional update**: reserve only if available ≥ requested, with an explicit tenant predicate (an uncovered path under DEV-02, so it lives in a `@TenantScopedSqlAccess` class). With `allowPartial`, reserves what is available and reports the shortfall. Writes `InventoryAllocated` to the outbox. |
| `GET /v1/inventory/reservations/{id}` | Scope `inventory.read` | Returns the reservation with an ETag |
| `POST /v1/inventory/reservations/{id}/release` | Scope `inventory.reserve` | Requires If-Match. Returns the quantity to availability. Idempotent. This is the WMS §09 "Compensation" step. |

### 5.2 Acceptance criteria
Each criterion is an automated test in CI unless marked *(review)*.

| # | Criterion | Source |
|---|---|---|
| AC1 | **Ledger and balance are atomic.** A fault injected between the ledger write and the balance update leaves neither committed. | WMS §06; CLAUDE.md invariants |
| AC2 | **No over-allocation.** Concurrent reservations of 700 and 500 against 1,000 available, repeated 500 times, never reserve more than 1,000. With `allowPartial`, the second gets 300 and reports a shortfall of 200. `on_hand − reserved ≥ 0` holds after every run. | WMS §06 "Concurrency example"; §22 "Correctness" |
| AC3 | **Idempotency.** Repeating a request with the same key and payload returns the original response, and exactly one reservation exists. The same key with a different payload returns 409. A replayed receipt never posts twice. | WMS §06 "Reservation"; §22 "no duplicate movement posting" |
| AC4 | **Optimistic concurrency.** A stale If-Match returns 412. A release restores availability, and a second release changes nothing. | WMS §19 "Concurrency"; §09 "Compensation" |
| AC5 | **Tenant isolation.** Every endpoint and repository passes `@CrossTenantTest` (404, no change), and the coverage gate passes. A conflicting `X-Tenant-ID` header has no effect. A token from an unknown issuer returns 401 **without any outbound HTTP call** (asserted with a mock server). A wrong-audience token returns 401. | DEV-02, DEV-03; FEDRAMP §8; WMS §22 "no cross-tenant access" |
| AC6 | **Authorization.** Every handler has `@PreAuthorize` (ArchUnit). A missing scope returns 403. A human with only the `picker` role cannot receive or reserve. | FEDRAMP §5 "Authorization"; WMS §16 |
| AC7 | **Audit.** Every state change and every 401/403 produces an `AuditEvent` with all required fields, in the same transaction. The log scan finds no tokens or secrets. Stopping the relay turns health DOWN and increments `rollingstone_audit_relay_failures_total`. | FEDRAMP §10; WMS §15 "Audit" |
| AC8 | **Events.** `InventoryReceived` and `InventoryAllocated` carry the full WMS §17 envelope (event ID, type, schema version, tenant, facility, aggregate ID/version, timestamp, correlation and causation IDs) and reach Kafka at least once (Testcontainers). Duplicate delivery is harmless to an idempotent consumer stub. | WMS §17 "Event envelope", "Reliability" |
| AC9 | **FIPS.** The service starts only with BC-FIPS in approved-only mode, and a negative startup test proves it refuses otherwise. JDBC to MySQL uses TLS with approved cipher suites in CI. A cryptographic-inventory entry exists. | DEV-01; FEDRAMP §7 |
| AC10 | **Least privilege.** The runtime MySQL user is denied DDL and any other schema (test). The service has its own Keycloak audience client and its own k8s service account *(review of manifests)*. | DEV-02 control 4; CLAUDE.md least privilege |
| AC11 | **Latency smoke test.** Reservation API p95 under 500 ms at the agreed CI load profile. Reported in Phase 2; becomes a gate in Phase 3. | WMS §22 "Latency" |
| AC12 | **Pipeline.** Every CI stage is green on the slice: gitleaks clean, SBOMs archived, no unapproved critical or high findings, image signed in the federal pipeline. | FEDRAMP §13, §14 |
| AC13 | **Traceability** *(review)*. Each module header carries an `Implements:` line. ADRs record the Phase 2 choices not already in a DEV entry: 404 for cross-tenant access, the provisional topic name (C10), and the Jib base image. | CLAUDE.md "Source of truth"; FEDRAMP §21 |

---

## 6. Out of scope and next steps

**Out of scope for Phase 2:**
- every service other than `rollingstone-inventory-service`
- Kafka consumers
- service-to-service calls (G15)
- the RF client and badge + PIN authenticator (DEV-06, G17)
- facility, zone and owner scope checks (G8; needs `rollingstone-access-service`)
- chatbots and AI employees (G1, G2, G19; DEV-11)
- Helm charts and deployment
- OpenTelemetry tracing beyond Actuator health and metrics

**Phase 3 candidates:**
- decide G15 and C10
- build `rollingstone-audit-service`, `rollingstone-access-service` and `rollingstone-tenant-service` (MAP rows 24, 2, 1; FEDRAMP §22 Q1–Q2)
- extract the crypto starter, and add the REST-client and messaging starters (FEDRAMP §5 "Reusable Maven artifacts")
- make AC11 a gate

## Revision log

| Date | Change |
|---|---|
| 2026-12-09 | Created. Proposed for approval. |

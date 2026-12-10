# Rollingstone

Rollingstone is a multi-tenant, FedRAMP-ready (Moderate-equivalent target) supply-chain SaaS platform
centred on warehouse management for multi-warehouse, omnichannel fulfillment with industrial automation.

## POC scope (ADR-0001)
- Rollingstone is an **advanced demonstration of FedRAMP-grade SaaS engineering, not an ATO submission**.
  Never present its output as an SSP, an authorization package or authorization evidence.
- **Synthetic data only**: no real customer, agency, CUI or personal data.
- **Build and demonstrate every technical control for real, with tests**:
  - tenant isolation
  - Keycloak realm-per-tenant
  - `private_key_jwt`
  - DPoP
  - audit
  - BC-FIPS approved-only mode
  - supply-chain scanning
  - agent authorization
- **Never block on**:
  - AWS GovCloud
  - a self-managed GitLab
  - CA-3 agreements
  - assessor (3PAO) confirmations
  - FIPS-mode Keycloak (G21)

  Document each of these where it applies as **"Production: …"**, saying what would change.
- **The specs and DEV entries still describe the production target.** ADR-0001 decides only what the POC defers.
  The rules below marked **POC** or **Production** follow it.

## Platform
- **Spring Boot microservices**: one owning service per bounded context, as listed in `docs/specs/SERVICE_MAP.md`
  (cite as **MAP <service>**; DEV-08). Check the map before creating a service or a table.
  - **Wave planning**: `rollingstone-wave-planning-service`. It covers WMS §07 waveless, §08, and §09 (whole Wave state
    model and failure states, the release saga in Temporal, compensation).
  - **Execution**: `rollingstone-execution-service`. It covers WMS §10 tasks/picking, §09 19–24, and §13 server-side
    validation. Pack/ship, equipment and edge are separate services (MAP rows 15, 19, 20).
  - **Monitoring** is three separate concerns, all kept apart:
    1. The business control tower, `rollingstone-control-tower-service` (WMS §23). It works from projections
       only and never reads transactional databases.
    2. Technical observability: the platform OpenTelemetry/Prometheus/Grafana stack, fed by
       `rollingstone-observability-starter` (WMS §20, §21).
    3. Security operations: `rollingstone-audit-service`, `rollingstone-compliance-service` and the SIEM/SOC
       (FEDRAMP §10, §16, §19). Audit events never travel through the operational log pipeline.
  - **Single writers**:
    - `rollingstone-inventory-service` alone writes balances, the ledger and reservations.
    - Wave planning alone writes Waves. Execution alone writes Tasks. `rollingstone-order-service` alone writes Orders.
  - **Data ownership**: never write another service's schema. Cross-context writes go through the owner's API
    (with idempotency key and If-Match). Reads use events or projections the consumer owns (WMS §03, §18).
  - **Spec status**: services marked "Spec (thin)" or "Proposed — not in spec" in the map have a reserved boundary
    only. Raise a spec gap (G19) before building their behavior.
- **Python Flask agentic chatbots**: conversational assistants with authorized read/diagnostic tools.
  Proposed actions go through deterministic validation and approval (WMS §23 "AI assistant"; FEDRAMP §6, §18).
  Flask never writes business state directly. It calls the Spring APIs.
- **AI employees**: autonomous agents doing warehouse work as non-human principals, through the same
  APIs, policies and audit trail as humans. Neither spec defines them yet (G1), so raise a spec gap
  before building new AI-employee capability.
- **AI model provider (ADR-0001, DEV-11)**:
  - **All model calls go through the `rollingstone_model` provider interface.** Agent and chatbot code never imports
    a vendor SDK directly.
  - The provider is selected by `ROLLINGSTONE_MODEL_PROVIDER`:
    - `anthropic`: the Anthropic API through the official `anthropic` SDK. This is the **POC** default.
    - `bedrock-govcloud`: a **stub** that fails clearly.
    - `fake`: deterministic responses, used by all tests. **CI makes no live model calls.**
  - **No silent fallback.** An unknown or misconfigured provider fails at startup, and `bedrock-govcloud` never
    falls back to `anthropic`.
  - Pin the model ID in configuration. Use only capabilities both providers offer; anything provider-specific needs an ADR.
  - The agent loop and tools run in Rollingstone code. Managed Agents is not used.
  - Every model call is audited with provider, model, tool and action.
  - The Anthropic API key comes from the environment or a git-ignored secret file, never from source.
    The stack runs without it.
  - **Production (DEV-11)**: the federal environment uses only `bedrock-govcloud`, meaning Anthropic Claude on Amazon
    Bedrock in AWS GovCloud (US). It runs over a private path with FIPS endpoints where offered, one IAM role per
    workload limited to the approved model ARNs, no static AWS keys, and model IDs pinned to what Bedrock lists in
    GovCloud. The commercial deployment never uses the federal AWS account.

## Source of truth
- `docs/specs/*.md` are authoritative: `WMS_SaaS_Architecture_and_Design.md` (cite as **WMS §NN**)
  and `FedRAMP_Supply_Chain_SaaS_Architecture.md` (cite as **FEDRAMP §N**). The PDFs are archive copies.
- `docs/adr/ADR-NNNN-*.md` (cite as **ADR-NNNN**) record decisions made inside the specs and DEV entries.
  ADR-0001 sets the POC scope.
- `docs/specs/DEVIATIONS.md` (cite as **DEV-NN**) records Rollingstone deviations and binding decisions.
  Where it conflicts with spec text, **DEVIATIONS.md wins**. Cite the DEV ID together with the spec section,
  e.g. `Implements: WMS §14 "Isolation"; DEV-02`.
- **Every change cites the section(s) it implements**, e.g. `Implements: WMS §09 "State model"; FEDRAMP §10 "Event schema"`.
  Cite in the commit message, in the PR description, and in the header of new modules and ADRs.
- If no section covers a change, or the sections conflict, stop and ask. Never resolve it by assumption.
  Known conflicts and gaps are in `docs/analysis/spec-gap-analysis.md` (IDs C*, G*). Reference the ID.
- Specs change only through an explicit edit to `docs/specs/*.md` with a revision note.

## Boundary (DEV-07)
- The FedRAMP boundary holds the **complete** SaaS: every service in the map, the federal Keycloak, the audit
  pipeline, the chatbots and the AI employees.
- **Federal environment:**
  - US authorized regions only, with failover inside the same authorization.
  - Dedicated accounts, clusters, Keycloak, MySQL, RabbitMQ, Redis, Temporal, keys, logs, backups, CI/CD and registries.
- **Commercial deployment:**
  - US, Europe and Asia, from the same codebase but deployed through its own pipeline.
  - It shares **nothing** with the federal environment: no infrastructure, identity, data stores, keys, logs or backups.
  - Configuration, code paths and data replication never reference the other environment.
- **External connections** are limited to customer/agency systems (including suppliers connected on the customer's
  behalf) and carriers.
  - Each connection is a documented CA-3 interconnection entering through `rollingstone-api-gateway`.
    **POC**: connections are simulated with test doubles, and each has a draft CA-3 record.
    **Production**: signed CA-3 agreements are required before a connection is enabled.
  - No third-party VANs: EDI is translated in `rollingstone-integration-service`.
- **No outbound third-party calls.** Never add an outbound call to a third-party service (email/SMS, LLM API,
  analytics SaaS, webhooks) unless it is a documented interconnection or a leveraged FedRAMP-authorized service.
  Otherwise stop and ask. Still open: edge/OT (G3).
  - **POC exception (ADR-0001)**: the Anthropic API, called only from chatbot and agent workloads, only through
    `rollingstone_model`, and only with synthetic data. **Production**: none; models are reached through Bedrock in GovCloud.
- **Ingress paths (DEV-10)**: there are exactly three, all behind the same perimeter:
  1. `rollingstone-api-gateway` for REST, webhooks and AS2.
  2. The dedicated SFTP entry point: key authentication only, one tenant-scoped directory per connection.
  3. The federal Keycloak's public federation endpoints for agency SSO. The admin console and Admin API are never public.
  
  Every SFTP partner and every agency IdP has its own CA-3 record.

## Stack rules
- **Versions (DEV-01)**:
  - **Java 21 LTS**, for services and for the federal Keycloak. It is the newest LTS listed on BC-FIPS CMVP certificate
    #4743, and G18 is closed.
  - **BC-FIPS 2.0.0** (BC-FJA, certificate #4743) for services. **Never depend on an interim CMVP certificate.**
    Keycloak moves to BC-FIPS 2.1.x only under a non-interim certificate (G21).
  - **Spring Boot 4.1.x** (Spring Framework 7, Spring Security 7) on the latest 4.1 patch, pinned through the BOM.
    No other Boot line is allowed.
  - **MySQL 8.4 LTS**.
  - **Keycloak 26.x** on the latest patch.
  - **RabbitMQ 4.x** on the latest patch of the latest minor (DEV-13).
  - Spring Security runs as the resource server. **No Quarkus** (DEV-09). Every adapter,
    edge service and connector is Spring Boot with the shared starters. Any other framework needs an ADR and a DEV amendment.
- **Keycloak topology (DEV-03)**:
  - The federal environment has its own separate Keycloak deployment.
  - **One realm per tenant** (`rollingstone-<tenant-key>`).
  - Services validate tokens with Spring Security's multi-issuer `AuthenticationManagerResolver`, which accepts
    only issuers on the tenant-registry allowlist. Tokens from unknown issuers are rejected before any JWKS fetch.
  - **Workload tokens (DEV-12)**:
    - Tenant-scoped service-to-service calls use `rollingstone-<service>-client` in the **tenant's own realm**.
      On-behalf-of calls use same-realm token exchange.
    - Tenant-less platform calls use the `rollingstone-platform` realm, whose tokens have no tenant.
    - Per-tenant workload clients are created **only by automation from the realm template**. Never create or
      edit clients by hand or through the admin console; change the template through a merge request.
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
- **RabbitMQ 4.x (DEV-13, ADR-0005)** for events (transactional outbox, publisher confirms, idempotent consumers,
  WMS §17). Services never declare topology: it lives in `infra/rabbitmq/definitions.json.tmpl`, with one broker user
  per service that may write only to its own exchanges. Audit events use the separate `rollingstone-audit` vhost.
  Redis (never the correctness mechanism, WMS §06), Temporal (WMS §20).
- Python Flask behind Gunicorn, never in debug mode (FEDRAMP §6).
- **CI (ADR-0001)**: GitHub Actions on `github.com/binitdatta/rollingstone_secured_scm`.
  - Least-privilege `permissions` on every workflow and job.
  - Third-party actions pinned to a full commit SHA.
  - No `pull_request_target` on untrusted code.
  - Cosign keyless image signing.
  - Ruleset on `main`: pull requests only, all checks required, signed commits, no force pushes or deletions,
    and **0 required approvals** while there is one maintainer.
  - **Production**: a self-managed GitLab inside the boundary, with FIPS-enabled self-hosted runners and KMS-held signing keys.
    **Two-person review** is required on every change.
- **Local stack (ADR-0001)**: Docker Compose (MySQL 8.4, Keycloak 26 with imported realms), runnable by anyone after a
  clone. Tests use Testcontainers with the same digest-pinned images.
- **Brand: "Rollingstone" everywhere.** UI text and docs use `Rollingstone`. Identifiers use `rollingstone`:
  Java `com.rollingstone.*`, Maven `rollingstone-*-starter`, Python `rollingstone_*`
  (FEDRAMP §6 `platform_*` becomes `rollingstone_*`), Keycloak realms/clients `rollingstone-*`,
  and k8s namespaces `rollingstone-*`. Never "Rolling Stone", "RollingStone" or a generic "WMS"/"platform" product name.

## FedRAMP rules (non-negotiable)
- **FIPS-validated crypto only** (FEDRAMP §7): FIPS 140-3 validated modules in approved mode.
  - Java uses the BC-FIPS 2.0.0 validated JCE provider (certificate #4743), on Java 21, which is listed in the certificate's
    tested configurations (DEV-01). Re-check the certificate before changing the BC-FIPS or Java version.
    Python, MySQL and Redis use a validated OpenSSL 3 FIPS provider.
    **Production**: Keycloak runs in FIPS strict mode on Java 21, on FIPS-enabled hosts (G21).
    **POC**: Keycloak runs in non-FIPS mode (ADR-0001), but realms keep strict-mode-compatible settings
    (PBKDF2 with a minimum length of 14, RSA ≥ 2048, no `RSA1_5`). Never relax BC-FIPS approved-only mode in services.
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
  - **POC**: local secrets and keys are generated by the bootstrap script into git-ignored files.
    **Production**: a secret manager or KMS with workload identity.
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

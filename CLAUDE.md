# Rollingstone

Rollingstone is a multi-tenant, FedRAMP-ready (Moderate-equivalent target) supply-chain SaaS platform
centred on warehouse management for multi-warehouse, omnichannel fulfillment with industrial automation.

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
- **AI model provider (DEV-11)**: in the federal environment, chatbots and AI employees use **Anthropic Claude
  on Amazon Bedrock in AWS GovCloud (US)** only. Rules:
  - Calls take a private path (no public internet). Use FIPS endpoints where offered.
  - Each workload has its own IAM role, limited to the approved model ARNs. No static AWS keys.
  - Pin model IDs to what Bedrock lists in GovCloud.
  - The agent loop and tools run inside the boundary in Rollingstone code. Managed Agents is not used.
  - Every model call is audited with model, tool and action.
  - The commercial deployment never uses the federal AWS account.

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

## Boundary (DEV-07)
- The FedRAMP boundary holds the **complete** SaaS: every service in the map, the federal Keycloak, the audit
  pipeline, the chatbots and the AI employees.
- **Federal environment:**
  - US authorized regions only, with failover inside the same authorization.
  - Dedicated accounts, clusters, Keycloak, MySQL, Kafka, Redis, Temporal, keys, logs, backups, CI/CD and registries.
- **Commercial deployment:**
  - US, Europe and Asia, from the same codebase but deployed through its own pipeline.
  - It shares **nothing** with the federal environment: no infrastructure, identity, data stores, keys, logs or backups.
  - Configuration, code paths and data replication never reference the other environment.
- **External connections** are limited to customer/agency systems (including suppliers connected on the customer's
  behalf) and carriers.
  - Each connection is a documented CA-3 interconnection entering through `rollingstone-api-gateway`.
  - No third-party VANs: EDI is translated in `rollingstone-integration-service`.
- **No outbound third-party calls.** Never add an outbound call to a third-party service (email/SMS, LLM API,
  analytics SaaS, webhooks) unless it is a documented interconnection or a leveraged FedRAMP-authorized service.
  Otherwise stop and ask. Still open: edge/OT (G3).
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
- Kafka (transactional outbox, idempotent consumers, WMS §17), Redis (never the correctness mechanism,
  WMS §06), Temporal (WMS §20).
- Python Flask behind Gunicorn, never in debug mode (FEDRAMP §6).
- **Brand: "Rollingstone" everywhere.** UI text and docs use `Rollingstone`. Identifiers use `rollingstone`:
  Java `com.rollingstone.*`, Maven `rollingstone-*-starter`, Python `rollingstone_*`
  (FEDRAMP §6 `platform_*` becomes `rollingstone_*`), Keycloak realms/clients `rollingstone-*`,
  and k8s namespaces `rollingstone-*`. Never "Rolling Stone", "RollingStone" or a generic "WMS"/"platform" product name.

## FedRAMP rules (non-negotiable)
- **FIPS-validated crypto only** (FEDRAMP §7): FIPS 140-3 validated modules in approved mode.
  - Java uses the BC-FIPS 2.0.0 validated JCE provider (certificate #4743), on Java 21, which is listed in the certificate's
    tested configurations (DEV-01). Re-check the certificate before changing the BC-FIPS or Java version.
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

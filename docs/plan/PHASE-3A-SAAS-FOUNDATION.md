# Rollingstone Phase 3a: SaaS foundation, facility and master data, portal shell

> **Product:** Rollingstone · **Status:** Approved 2026-12-10; Section 0 decisions made. · **Date:** 2026-12-10
> **Implements:** WMS §02, §03 "SaaS and facility", §04, §14 "Isolation", "Provisioning", §15, §16, §17, §18 "Facility", "Equipment and security", §19; FEDRAMP §3, §4, §5, §8, §10, §11; MAP rows 1–4, 8 (DEV-08); DEV-02, DEV-03, DEV-04, DEV-06, DEV-12; ADR-0001; G8, G9, G19
> **Inputs:** `docs/plan/ROADMAP.md`, `docs/plan/PHASE-2-FOUNDATION.md`, `docs/specs/*.md`, `docs/analysis/spec-gap-analysis.md`

Phase 3a builds the SaaS foundation that every later business capability sits on, and gives Rollingstone its first screens.

**Outcome you can see at the checkpoint:**
1. A platform operator provisions tenants `tenant-a` and `tenant-b` with one API call each.
   `rollingstone-tenant-service` creates each realm from the template and registers its issuer, and the other services start trusting it.
2. The tenant-a administrator signs in to the portal at `http://localhost:4200` (password + passkey) and sees only tenant-a.
3. They create warehouse `WH1` with its buildings, zones and generated bin locations, and add items and partners.
   Sensitive master-data changes wait for a second person's approval.
4. They give a supervisor access to `WH1` only. The supervisor signs in and sees `WH1` and its inventory, and nothing in `WH2`.
5. A receipt to an unknown or blocked location, or for an unknown item, is refused by the inventory service.

**Local-first (ROADMAP):** done means the local test suites pass and you complete the checkpoint. GitHub CI and cloud deployment are not part of this phase.

### POC scope: production deltas in this phase (ADR-0001)
| Area | Phase 3a (POC) | Production: what would change |
|---|---|---|
| Hosting | Your Mac: native MySQL, Keycloak, RabbitMQ; services run from IntelliJ or `java -jar`; portal on `ng serve` | Federal environment in an authorized US region; Kubernetes; managed stores (DEV-07; GCP needs an ADR first) |
| Ingress | Angular dev-server proxy stands in for the gateway (`/api/<service>` → service port) | `rollingstone-api-gateway` (Phase 3b; DEV-10) |
| Tenant tiers | **Standard** only (shared cell, logically isolated data) | Professional (dedicated DB), Enterprise (dedicated cell), Regulated (WMS §14) |
| Provisioning identity | `rollingstone-tenant-provisioner` client in the `master` realm, `private_key_jwt`, key in a git-ignored file | Key in KMS; break-glass and JIT for humans (FEDRAMP §4 "Administration") |
| Keycloak | Non-FIPS mode; realms keep strict-mode-compatible settings | FIPS strict mode once G21 is resolved |
| First tenant administrator | Created by provisioning with a one-time temporary password shown once to the operator; password change and passkey registration forced at first sign-in | Federated agency IdP (PIV/CAC) where applicable; invitation through an authorized channel |
| RabbitMQ (DEV-13) | Single node, plaintext AMQP on localhost | TLS only with a FIPS provider, three-node quorum queues and streams, credentials from the secret manager (ADR-0005; FEDRAMP §8, §12) |
| Portal hosting | `ng serve` with the security headers configured | Static bundle behind the gateway; same CSP |

---

## 0. Decisions needed before building

The specs and DEV entries settle most of this phase. These did not, and the maintainer decided them on 2026-12-10:

| # | Decision (2026-12-10) | Recorded in |
|---|---|---|
| D1 | As recommended: the eight events, full state, streams without an age limit | WMS §17 revision R6; MAP rows 1–4; ADR-0005 revision |
| D2 | As recommended | ADR-0006 |
| D3 | All four kinds of change need dual approval, as listed below; roles as recommended | ADR-0006 §5; WMS §16 revision R6 |
| D4 | As recommended: the step machine now, Temporal in Phase 6 | this plan, §3.1 |
| D5 | As recommended: the organization-key landing page | this plan, §4 |
| D6 | **Keycloak stays 26.2.5 locally.** It is shared with the maintainer's other projects, so it is not upgraded. Rollingstone realms keep the RSA 4096 workaround, and tests keep Keycloak 26.8.2 | this plan, §1 |
| D7 | As recommended | this plan, §2.4 |

The options as proposed:

| # | Decision | Why it is open | Recommendation |
|---|---|---|---|
| **D1** | **Events for facility, master data, tenant and access.** | WMS §17 lists no events for these contexts, and MAP rows 1–4 publish "—". But CLAUDE.md and WMS §03 require other services to read them through events and their own projections. Gap: no spec text. | Amend WMS §17 (with a revision note) and MAP rows 1–4: `TenantActivated`, `TenantSuspended`; `UserScopeChanged`, `UserDisabled`; `WarehouseChanged`, `LocationChanged`; `ItemChanged`, `PartnerChanged`. Each is a full-state "changed" event keyed by aggregate ID, so consumers can rebuild projections by replaying the context's stream (ADR-0005; RabbitMQ has no compaction, so these streams keep unlimited retention or the owner offers a snapshot API). |
| **D2** | **Policy engine for facility, zone and owner scopes (G8).** | WMS §20 says "OPA or equivalent"; G8 asks for an ADR. | **ADR-0006:** an in-process evaluator in a new `rollingstone-policy-starter`. Each service keeps its own projection of user scopes, fed by `UserScopeChanged` (CLAUDE.md: reads use projections). No scope means deny. The evaluator's version is written to the audit `policy version` field. OPA remains possible later behind the same interface. |
| **D3** | **What counts as "sensitive master data" for dual approval (FEDRAMP §11), and who approves (G9).** | Neither spec lists the fields, and WMS §16 has no master-data role. | Dual approval (maker ≠ checker) for: activating or deactivating a **supplier**, **carrier** or **inventory owner**; changing a partner's identifiers; changing an item's **lot or serial requirements** or **UOM conversions**. Two new roles: `master-data-maintainer` (proposes) and `master-data-approver` (approves; never their own change). Please correct this list from your floor experience. |
| **D4** | **Tenant provisioning orchestration.** | WMS §17 calls for durable workflow orchestration of multi-domain operations; Temporal arrives in Phase 6. | A persisted, resumable step machine in `rollingstone-tenant-service`. Every step is idempotent. A failure before activation compensates by deleting the realm. Move it to Temporal in Phase 6. The alternative is installing Temporal now. |
| **D5** | **How the portal knows which realm to sign in to.** | Realm-per-tenant (DEV-03) needs home-realm discovery; the specs don't say how. | A landing page asks for the organization key (e.g. `tenant-a`) and redirects to realm `rollingstone-tenant-a`. The browser remembers the key for convenience only; the tenant still comes from the validated issuer. Production: a per-tenant hostname. |
| **D6** | **Keycloak 26.8.x before this phase.** | Your 26.2.5 rejects RSA 3072 keys, so your realms use the 4096 workaround; tests use 26.8.2. | Upgrade now (your data dir is re-creatable: realms are re-provisioned in this phase anyway). Not blocking: 3a works on 26.2.5 with the 4096 override. |
| **D7** | **Workload keys: the DEV-12 JWKS URL form.** | Phase 2 imports one public key per client and tenant. DEV-12 says one key pair per service, published by JWKS URL. Provisioning new tenants is much simpler with DEV-12's form. | Each service publishes its public key set on its management port (`/internal/jwks`, inside the boundary); workload clients in every realm reference it. One private key per service in a git-ignored file. |

---

## 1. Entry conditions on this Mac

| Item | Now | Needed | Action (you run it) |
|---|---|---|---|
| RabbitMQ | 4.0.6 (Homebrew), running | 4.x; 4.4.x recommended (tests pin 4.4.1) | nothing to install; `setup.sh rabbitmq` imports the topology. Upgrading needs the generic-UNIX tarball, since Homebrew has no Intel bottles |
| Node.js | **24.24.0, installed 2026-12-10** (nodejs.org installer) | Angular 22 requires **≥ 24.15** (or 22.22.3+) | done |
| Angular CLI | 19.2 global | none global: the project pins its own CLI | nothing; `npx ng` uses the project's version |
| Keycloak | 26.2.5, shared with other projects | 26.x | none: stays 26.2.5 (D6). Only `rollingstone-*` realms and the provisioner client in `master` are added |
| Passkey | — | privileged roles (tenant administrator) need WebAuthn | Touch ID or iCloud Keychain in Chrome or Safari; works on `localhost` |

**Ports** (README "Local ports" table gets these rows):

| Service | App | Management |
|---|---|---|
| `rollingstone-inventory-service` | 8090 | 8091 |
| `rollingstone-tenant-service` | 8092 | 8093 |
| `rollingstone-access-service` | 8094 | 8095 |
| `rollingstone-facility-service` | 8096 | 8097 |
| `rollingstone-masterdata-service` | 8098 | 8099 |
| RabbitMQ (your own) | 5672 | 15672 (console) |
| Portal (`ng serve`) | 4200 | — |

All are free on your Mac today (checked 2026-12-10).

---

## 2. Shared building blocks

### 2.1 `rollingstone-messaging-starter` (FEDRAMP §5 "Reusable Maven artifacts"; WMS §17 "Reliability")
- Moves the transactional outbox, relay and event envelope out of the inventory service, unchanged in behavior. The inventory tests stay green.
- **Adds the consumer side:**
  - an inbox table per consuming service (deduplicates by event ID; at-least-once delivery);
  - tenant validation on consumption (FEDRAMP §8 "Messaging"): the envelope's tenant must be a registered, active tenant, otherwise the event goes to the consumer's dead-letter queue and an audit event is raised;
  - one quorum queue per consumer with a single active consumer, a delivery limit and a dead-letter queue (ADR-0005), plus a replay command that re-reads the context's stream.
- **Projections:** a small base for "full-state changed" events, keyed by tenant and aggregate ID, ignoring older aggregate versions.
- **Built (section 1, 2026-12-10):**
  - the outbox, relay and envelope;
  - the inbox, with checks of exchange, publisher (`user_id`), envelope and tenant before any work: refused events
    are dead-lettered and audited;
  - full-state projections;
  - the topology for the four new contexts.

  The **replay command** moves to section 3, with its first real use: the issuer allowlist read from the tenant
  stream (§2.2).
- **Section 5 addition:** `DomainEvents.appendAll` writes many events of one type as JDBC batches, in the business
  transaction, for bulk changes such as location generation.
- Exchanges, streams and queues follow ADR-0005: `rollingstone.<context>.events`, routing key `<tenant>.<EventType>`. RabbitMQ has no log compaction, so reference-data streams (tenant, access, facility, master data) keep unlimited retention, or the owner offers a snapshot API (decided with D1). Every new user, queue and permission goes into `infra/rabbitmq/definitions.json.tmpl` with a permissions test.

### 2.2 Issuer allowlist from the tenant registry (DEV-03)
- Today each service reads `rollingstone.security.trusted-issuers` from configuration.
- In 3a the security starter's allowlist is fed by the tenant registry: a projection of `TenantActivated` / `TenantSuspended` from the `rollingstone.tenant.events.stream` stream (unlimited retention), read from its first offset at startup.
- **Unchanged guarantees:** unknown issuers are rejected before any discovery or JWKS fetch. An empty registry trusts nothing (fail closed).
- A suspended tenant's issuer is removed, so its tokens are refused within the event lag. A test measures the lag.
- The platform issuer stays in static configuration and is trusted only by platform endpoints (DEV-12 point 2).
- **Built (section 3, 2026-12-10):**
  - **`TenantStreamRegistry`** in the messaging starter. It is enabled by
    `rollingstone.messaging.tenant-registry.enabled` and refuses a static `trusted-issuers` list.
    - At startup it reads the tenant stream from its first offset and stays subscribed.
    - Each service user may read only that stream (ADR-0005 §5).
    - The service is not ready until the registry has caught up and is consuming. Startup fails after 30 seconds.
  - **Each event is accepted only if all of these hold**, otherwise it is refused and audited:
    - it was published by `rollingstone-tenant-service`;
    - its issuer is exactly `<keycloak-url>/realms/rollingstone-<key>`;
    - its key is not reserved (`platform`);
    - its aggregate version is newer than the last one seen.
  - **Measured lag** from suspension to the first refused token: 63 ms at the tenant service and 47 ms at
    inventory, against a 5-second limit in the tests.
  - **Inventory** now trusts tenants only through the registry. Its static issuers are gone, and `TenantTrustIT`
    measures its lag.
  - **The platform issuer** is accepted only on `rollingstone.security.platform-paths` (default `/v1/platform/**`).
    There, tenant issuers are refused, and so is any token carrying a `tenant` claim.
  - **Replay:** the replay command is the registry's startup replay. The per-projection replay command comes with the
    first projection consumer (section 5).

### 2.3 `rollingstone-policy-starter` (D2; G8; WMS §15 "Scope model", "Policy checks"; FEDRAMP §11 "Policy dimensions")
- **Dimensions in 3a:** tenant (from the token, unchanged), role, facility, zone, owner, resource, action. Shift, certification and device trust arrive with execution (Phase 7).
- **Projection:** each service holds `user_scope_projection` in its own schema, fed by `UserScopeChanged` and `UserDisabled`.
- **Use:** `@PreAuthorize("hasAuthority('SCOPE_facility.read') and @policy.facility(#warehouseId)")`, plus query filters for lists: a supervisor's list of locations is filtered to their facilities in the SQL, with the tenant predicate (DEV-02).
- **Rules:** no scope record means deny. Tenant-wide access is an explicit `ALL` grant, never implied by a role. Network directors get tenant-wide read through such a grant (WMS §16).
- Every decision is audited with the policy version.
- Out-of-scope reads return 404, like cross-tenant reads (ADR-0002), so a supervisor can't probe another warehouse's IDs.
- **Built (section 4, 2026-12-11):**
  - **The evaluator is in-process** (ADR-0006). `@policy.facility(id)` either passes or answers 404. `PolicyChecks`
    also gives list filters (`ScopeFilter`, a SQL predicate with the tenant), maker-checker
    (`requireDifferentApprover`) and separation of duties (`requireNotSelf`).
  - **Workloads** (actor `service`) are limited by their OAuth scopes, never by facility.
  - **A disabled user is refused on their next request** (401). The security starter gained a `PrincipalGate`
    extension point; the policy starter's `DisabledUserGate` uses it, and the refusal is audited.
  - **The policy version** `rollingstone-policy-1` is appended to each service's own, e.g. `access-v1+rollingstone-policy-1`.
  - **Measured in the tests:** a scope change took effect 33 ms after the event was published, and a disable
    refused the next token after 44 ms.
  - **Changes from the plan text above:**
    - **No checking service consumes the access stream yet.** Consumer queues and broker users arrive with each
      checking service (sections 5–7). The projection, its handler and the consumer are proven by the starter's
      `PolicyIT`.
    - **The access service reads its own tables** (`AuthoritativeScopes`) instead of a projection of its own events.
- **Section 5 additions (2026-12-11):**
  - **`@policy.entireFacility(id)`** for configuring a facility as a whole. Only a grant on that facility (or `ALL`)
    with no zone and no owner covers it, so a zone supervisor can read the warehouse but not reconfigure it.
  - **The policy version is `rollingstone-policy-2`.**
- **Section 6 additions (2026-12-11): tenant-level resources** (master data belongs to no warehouse):
  - **Reading** uses `ScopedResource.tenantLevel(owner)`. Any grant covers its facility dimension, so a WH1
    supervisor reads every item; a grant with an owner still narrows it to that owner's data.
  - **Changing** uses `ScopedResource.tenantWide(owner)`. Only an `ALL` grant covers it, narrowed by the grant's
    owner. A partner shared by every owner (supplier, store, carrier) needs `ALL` with no owner.
  - **`ScopeFilter.ownerPredicate(column)`** filters lists by owner only: any grant without an owner sees every row.
  - **The policy version is `rollingstone-policy-3`.** Recorded in ADR-0006's revision log.

### 2.4 Keycloak: template, platform realm and provisioner
- **Realm template** additions:
  - audience scopes for the four new services on `rollingstone-web`;
  - workload clients by JWKS URL (D7) for the tenant, access and inventory services;
  - the access service's service account gets `realm-management` `view-users` and `manage-users` only, **never `manage-clients`** (DEV-12 "Prevent");
  - roles from D3;
  - the first tenant administrator gets required actions: update password, register passkey.
- **Platform realm** `rollingstone-platform`, from its own template: a `platform-operator` human role (privileged: passkey) and no `tenant` claim on any token (DEV-12 point 2).
- **Provisioner:** `rollingstone-tenant-provisioner`, a `private_key_jwt` client in `master` with `create-realm` only. `setup.sh platform` creates it once.
- **Tests** (`KeycloakRealmIT` and new ones): no client except the provisioner can manage clients in a tenant realm; platform tokens have no `tenant` claim and are refused by tenant endpoints; workload clients authenticate through the JWKS URL.
- **Built (section 2, 2026-12-10):**
  - **Template version 2:**
    - roles `master-data-maintainer` and `master-data-approver`;
    - audience scopes and audience-only clients for the tenant, access, facility and master-data services;
    - scope `facility.configure`;
    - workload clients for the tenant and access services, by JWKS URL;
    - the access service account with `view-users` and `manage-users`, scoped to exactly those.
  - **Template version 3 (section 5):** the scope `access.bootstrap` replaces `facility.configure`. It is a default
    scope of `rollingstone-tenant-service-client` only, and its audience is the access service (see §3.1 step 7).
  - **The platform realm and the provisioner.** `setup.sh platform` imports the realm and creates the provisioner,
    with `create-realm` only and no default roles.
  - **The security starter** loads a service's key once and publishes the public half at `/actuator/jwks` on the
    management port.
  - **Changes from the plan text above:**
    - **Path:** `/actuator/jwks`, not `/internal/jwks`, so the existing management-port security applies unchanged.
    - **No inventory workload client yet.** Inventory calls no other service; a client is added when one needs it.
    - **"Refused by tenant endpoints"** is proved in section 3, where the platform issuer is configured. Here the
      tests prove that platform tokens carry no `tenant` claim.
  - **Found while testing on Keycloak 26.8.2:**
    - **New admin API requirements.** Admin API tokens need the `kc-admin-api` scope and the Admin API audience.
      Keycloak also allows an admin action only when the role is both held and within the client's scope.
    - **The provisioner therefore has full scope.** Its tokens carry no role claims, and its rights are exactly its
      role mappings.
    - **Realm names are visible.** Any holder of `create-realm` sees every realm's name, but no settings, users or
      clients.
  - **Keycloak 26.2.5 (D6):** 25 of 26 tests pass with RSA 4096 realm keys. The exception is DPoP for RF devices,
    which needs `--features=dpop` on that release; RF devices arrive in Phase 7.

---

## 3. Services

Every service gets:
- its own schema, a DML-only runtime user and a migration user;
- Flyway migrations with tenant-aware unique keys (WMS §18);
- the Hibernate tenant filter, resource-level tenant checks and explicit tenant predicates on native SQL (DEV-02);
- `@PreAuthorize` on every handler, deny by default; `@Audited` on every write;
- idempotency keys on POSTs and If-Match on mutable resources (WMS §19);
- cross-tenant negative tests for every repository and endpoint, plus out-of-scope negative tests;
- `PackagedJarFipsIT`, an architecture test, a crypto inventory file and a `.run/` configuration.

### 3.1 `rollingstone-tenant-service` (MAP row 1; WMS §14; FEDRAMP §3, §8; DEV-03, DEV-12)
- **Schema `rollingstone_tenant`:** tenant (key, name, status), subscription (tier: Standard only), cell mapping (`local-1`), feature flags, trusted issuer, provisioning run and its steps.
- **Platform API** (platform issuer only, role `platform-operator`):
  - `POST /v1/platform/tenants`: start provisioning (idempotency key)
  - `GET /v1/platform/tenants/{key}`: status and step history
  - `POST /v1/platform/tenants/{key}/suspend`
- **Provisioning steps (D4):**
  1. validate and reserve the tenant key;
  2. render the realm from the template and create it through the Admin API;
  3. verify discovery and keys;
  4. create the first tenant administrator (temporary password returned once, never stored or logged);
  5. register the issuer: publish `TenantActivated`;
  6. verify the tenant service's workload token in the new realm;
  7. give the first tenant administrator scope `ALL` through the access service (section 5; see "Built" below);
  8. `RESTRICT_DEFAULT_ROLE` (section 6): empty the realm's default role (see "Built" below).
- **Tenant API:** `GET /v1/tenant` for the portal: name, tier, feature flags.
- **Script:** `infra/local/api/tenant-api.sh` provisions, shows status and suspends.
- **Built (section 3, 2026-12-10):** port 8092, actuator and `/actuator/jwks` on 8093.
  - **Provisioning is a persisted step machine** (D4). A run holds a lease, and every step is recorded and audited.
    - **Before activation:** a failure removes the realm, but only one whose `rollingstone.provisioning-run`
      attribute names an attempt of this tenant. A realm the service did not create is never touched. The tenant
      becomes `FAILED`, and the next request starts a new attempt.
    - **After activation:** a failure leaves the tenant `ACTIVE`. The response is 202, and the same request resumes.
  - **Idempotency:** repeating a request changes nothing (200). A different request for the same key gets 409.
  - **The temporary password** is returned once. The tests prove it reaches neither the database, the audit trail,
    nor the logs.
  - **No JPA.** A Hibernate session requires a tenant, and platform calls have none. The service uses JDBC through
    `@TenantScopedSqlAccess` stores, under the same architecture rules as every service.
  - **After activation** the service relays `TenantActivated` at once and waits until its own registry trusts the
    issuer.
  - **Changes from the plan text above:**
    - **Step 6 is `WORKLOAD_ACCESS`.** It obtains the tenant service's own workload token in the new realm and checks
      its issuer and `tenant` claim.
    - **Step 7 is `ADMINISTRATOR_SCOPE` (section 5), instead of baseline facility configuration.** Under ADR-0006 a
      new tenant's administrator has no scope, so nobody could create its first warehouse. The step adds the
      `access.bootstrap` scope to the tenant service's client from the template (version 3). Then it calls the access
      service's `POST /v1/access/bootstrap/administrator-scope` with its workload token, and the first administrator
      gets `ALL`. The endpoint accepts only that client with that scope, acts only on a holder of
      `tenant-administrator`, and only while they have no scope record; otherwise it changes nothing. It is audited.
      There is no facility layout to apply by default: tenants create their own.
    - **Upgrading a provisioned tenant:** repeating the provision request for a tenant provisioned before a step
      existed runs only the new steps. The answer is 200 with outcome `UPDATED`.
    - **Step 8 is `RESTRICT_DEFAULT_ROLE` (section 6).** A realm created through the Admin API gets a default role
      holding `offline_access`, `uma_authorization` and the account roles, so every new user would hold them. The
      template's client scopes already refuse offline tokens (`invalid_scope`), but under DEV-05 nobody should hold
      the role either. The step removes every composite of `default-roles-<realm>` and records what it removed.
      Existing tenants get it by re-provisioning (`UPDATED`).
    - **No re-issue endpoint for the administrator's credential.** A lost temporary password is reset by an
      operator in Keycloak, until the access service (section 4) covers it.
    - **Suspension does not disable the realm.** Every service stops trusting the issuer; the realm and its sessions
      remain.
      **Production:** suspension also disables the realm and ends its sessions, through the provisioner.
    - **Platform audit events have no tenant** (DEV-12 point 2). Their resource is `tenant/<key>`, and their subject
      is the operator.
  - **Local stack (native, §5):** `setup.sh` gains the `rollingstone_tenant` schema and users and the service's
    properties file. Its `keycloak` step no longer imports tenant realms: it installs the inbound and wave-planning
    stand-in clients from the rendered template into provisioned realms, and refuses imported ones.
  - **Not yet wired for the Compose stack:** creating the provisioner client in the Compose Keycloak's master realm,
    and the tenant service's settings. Until section 9, provision on the native stack. Inventory on Compose trusts
    no tenant until one is provisioned.

### 3.2 `rollingstone-access-service` (MAP row 2; WMS §15, §16, §18; FEDRAMP §4, §5, §11; G8, G9)
- **Schema `rollingstone_access`:** role catalog (name, description, privileged flag, permissions), user scope (subject, facility or `ALL`, optional zone, optional owner), scope change history.
- **API** (tenant administrator):
  - list and view users (through the Keycloak Admin API of the caller's own realm);
  - grant and revoke non-privileged realm roles; privileged roles cannot be granted here in 3a;
  - set a user's scopes (If-Match);
  - disable a user and end their sessions (WMS §15 "Lifecycle").
- **Separation of duties:** nobody changes their own roles or scopes.
- **Users are not created here:** synthetic users come from provisioning and the setup script; no passwords pass through this API.
- **Events:** `UserScopeChanged`, `UserDisabled`.
- **Later (3b):** entitlement reviews, JIT elevation.
- **Built (section 4, 2026-12-11):** port 8094, actuator and `/actuator/jwks` on 8095.
  - **API:** `/v1/access`, for people with `tenant-administrator` only (never workloads):
    - `GET users`, `GET users/{id}`, `GET users/{id}/history`, `GET roles`;
    - `PUT` and `DELETE users/{id}/roles/{role}`;
    - `PUT users/{id}/scopes` and `POST users/{id}/disable`. Both need If-Match: 428 without it, 412 when it is
      stale.
  - **Keycloak:** every call goes through `rollingstone-access-service-client` in the caller's own realm
    (`view-users` and `manage-users` only). The tests prove that this client cannot list or create clients, change
    the realm, or read another realm or master (AC7).
  - **Disabling a user:** the user is disabled in Keycloak and every session ends first. Then the status is
    recorded and `UserDisabled` is published. A retry completes a half-done disable, and repeating it changes
    nothing.
  - **Separation of duties:** nobody changes their own roles, scopes or status (403, audited).
  - **Changes from the plan text above:**
    - **No stored role catalog.** It is read from the realm, so it never drifts from the template. Without
      `view-realm`, which the client is not given, Keycloak shows roles only through role mappings. So the catalog
      is read through the client's own service account, and **every composite role counts as privileged** (fail
      safe), as does the `rollingstone-privileged` marker.
    - **The schema** is `user_access` (status and version, the ETag), `user_scope`, `user_access_history`, `outbox`
      and `audit_outbox`.
  - **Tenant service, from the section 4 review:**
    - **`CrossTenantIT` with the coverage gate** is added. The test kit's gate now also runs in services without
      Spring Data.
    - **Migration V2** puts the tenant in the key of `provisioning_step`, with a foreign key to its tenant's run.
      Before it, `ON DUPLICATE KEY UPDATE` matched on the run ID alone.
  - **Local stack:**
    - Schema `rollingstone_access` with `rs_access_app` and `rs_access_migrator`, and the properties file.
    - The `keycloak` step adds the synthetic users controller, supervisor and picker to provisioned realms.
    - `infra/local/api/access-api.sh` signs in as the tenant administrator (with a passkey) and calls the API.

### 3.3 `rollingstone-facility-service` (MAP row 3; WMS §04 "Hierarchy", "Location attributes", "Physical zones"; §18 "Facility")
- **Schema `rollingstone_facility`:** warehouse > building > zone > aisle > bay > level > location (WMS §04 hierarchy). Zone types are the WMS §04 physical zones: receiving, QC, quarantine, reserve, forward pick, cross-dock, automation, packing, staging, shipping, returns.
- **Location attributes:** capacity, dimensions, weight limit, temperature class, hazard class, pick sequence, equipment accessibility, status (active, blocked, inactive).
- **API:** CRUD for the hierarchy; **bulk location generation** (aisles × bays × levels with a code pattern and pick sequence); block and unblock with a reason.
- **Rules:** codes unique per tenant and warehouse; locations are never deleted, only made inactive; facility-scoped reads through the policy starter.
- **Events:** `WarehouseChanged`, `LocationChanged`.
- **Deferred:** versioned facility rules with effective dates and approval (WMS §04 "Configuration") arrive with their first consumer, putaway in Phase 4. Validation "against open work" needs open work to exist.
- **Built (section 5, 2026-12-11):** port 8096, actuator on 8097.
  - **API `/v1/facility`:**
    - warehouses: list, get, create, update;
    - buildings and zones: add and update. They change through the warehouse aggregate, so they use its ETag;
    - locations: list (paged by code), get, create, update, block and unblock with a reason, and `generate`.
    - Every change to an existing resource needs If-Match: 428 without it, 412 when it is stale. Locations have no
      `DELETE` (405): they are made `INACTIVE`.
  - **Authorization** (ADR-0006):
    - roles: reading needs a person of the tenant; configuring needs `tenant-administrator`; blocking also allows
      `inventory-controller`, `inbound-supervisor` and `outbound-supervisor`. Workloads are refused (403): services
      read facility data from events;
    - scope: warehouses and locations outside it answer 404. Lists are filtered in SQL. Location reads and changes
      check the location's zone, and configuring a warehouse needs `@policy.entireFacility`.
  - **Bulk generation:** aisles × bays × levels, each a numeric range (optionally zero-padded) or a list of values.
    The code pattern holds `{aisle}`, `{bay}`, `{level}` and optionally `{zone}`. The pick sequence can be
    serpentine. At most 20,000 locations per request.
    - The whole expansion is validated before anything is written, and a code that exists already fails the whole
      request (409). The locations and their `LocationChanged` events are written in one transaction.
    - It needs an `Idempotency-Key`: the same key and request return the first result (200). The same key with
      another request gets 422.
    - **Measured in the tests:** 10,000 locations and their events in 4.3 s (JDBC batches rewritten as multi-row inserts; 41.6 s one row at a time).
  - **Events:** `WarehouseChanged` (the whole aggregate with buildings and zones) and `LocationChanged` (aggregate
    `<warehouse>/<code>`), full state, with the warehouse as the envelope's facility.
  - **Changes from the plan text above:**
    - **Aisle, bay and level are columns of a location**, not tables. They carry no attributes of their own in
      WMS §04, and a location's code identifies it.
    - **Equipment accessibility** is a set: `MANUAL`, `PALLET_JACK`, `FORKLIFT`, `REACH_TRUCK`, `ORDER_PICKER`, `AMR`,
      `ASRS` and `CONVEYOR`. The temperature class is `AMBIENT`, `CHILLED` or `FROZEN`.
  - **Known gap, the scope projection starts empty.** A service that joins later sees only access events published
    after its queue exists, since access events have no replay yet. Locally, re-set scopes after the facility queue
    is imported. The re-provision step publishes the first administrator's scope again only if they had none.
    Before production, the access context needs a replay or snapshot (§2.1, D1).
  - **Local stack:** schema `rollingstone_facility` with `rs_facility_app` and `rs_facility_migrator`; queue
    `rollingstone.access.events.facility` with its dead-letter queue; the properties file; `facility-api.sh`.

### 3.4 `rollingstone-masterdata-service` (MAP row 4; WMS §04 "Product master", "Business partners"; FEDRAMP §11 "Orders and suppliers")
- **Schema `rollingstone_masterdata`:**
  - item: SKU, description, GTINs/barcodes (unique per tenant), base UOM, UOM conversions, case and pallet configuration, dimensions, weight, lot and serial requirements, status;
  - business partner: type (supplier, store, inventory owner, carrier, customer destination), identifiers, address, service calendar, status;
  - change request: the dual-approval record (maker, checker, before and after, decision, reason).
- **Dual approval (D3):** sensitive changes create a pending change request; only a different person with the approver role can approve or reject. The change and its events happen only on approval. Each step is audited.
- **Events:** `ItemChanged`, `PartnerChanged`.
- **Built (section 6, 2026-12-11):** port 8098, actuator 8099. JDBC through `@TenantScopedSqlAccess` stores, as in
  sections 3–5.
  - **Maintainer decisions (2026-12-11):**
    - **An item belongs to one inventory owner** (3PL style). Its key is owner + SKU, so the same SKU may exist for
      two owners; a person whose grant names an owner sees only that owner's items. The owner must be an `ACTIVE`
      business partner of type `INVENTORY_OWNER` (400 if it is missing or of another type, 409 while it is inactive).
    - **A new supplier, carrier or inventory owner is created `INACTIVE`**, with its activation request pending in
      the same call. Stores and customer destinations are active at once.
    - **A new item's tracking and conversions take effect at once.** Only later changes to them need approval.
  - **API `/v1/masterdata`:**
    - partners: list (by type and status, paged by ID), get, create, update (name, address, time zone, service
      calendar: at once), `PUT …/identifiers` (202, a change request), `activate` and `deactivate` (200 for stores
      and customer destinations, 202 for the others);
    - items: list (by owner and status, paged by `owner/sku`), get, `GET /barcodes/{barcode}`, create, update
      (description, dimensions, pallet configuration, barcodes, status: at once), `PUT …/tracking` and
      `PUT …/uom-conversions` (202);
    - change requests: list (default `PENDING`), get, `approve`, `reject` (a reason is required), `withdraw`.
    - If-Match on every change to an existing record and on every decision: 428 without it, 412 when it is stale.
  - **Dual approval (ADR-0006 §5; AC8):**
    - A request records the kind, the target, the target's owner, the sensitive values `before` and `after`, the maker
      and, once decided, the checker, the decision and its reason.
    - **One pending request per record**, enforced by a unique key on a generated column; a second proposal is 409.
      Ordinary changes go on meanwhile and do not invalidate it.
    - **Approval applies `after` only if the record's sensitive values still equal `before`.** Otherwise it is 409
      and the request stays pending, to be rejected or withdrawn.
    - **The checker** holds `master-data-approver`, is not the maker (holding both roles does not help), and has the
      scope to make the change itself. The database refuses a checker equal to the maker as well
      (`ck_change_request_checker`). Two checkers racing decide a request once.
    - **Only the maker withdraws** (403 for anyone else). A withdrawal records no checker.
    - The change's event names the request as its causation ID, and every step is audited
      (`masterdata.change.approve|reject|withdraw`, `masterdata.partner.*`, `masterdata.item.*`).
  - **Authorization:** reading needs a person of the tenant; proposing needs `master-data-maintainer`; approving
    needs `master-data-approver`; the change-request lists need either. **Only people act on master data in 3a:**
    workloads and AI actors are refused (403). Services will read master data from its events; AI employees wait
    for G1. Scope uses the tenant-level rules of §2.3.
  - **Validation:** GTINs (8, 12, 13 or 14 digits) and GLNs carry a valid GS1 check digit; DUNS has 9 digits; SCAC
    2–4 capital letters; EDI `QUALIFIER:ID`. Identifiers are unique per tenant and scheme; barcodes are unique per
    tenant. A barcode's unit must be the base unit or a converted one (400), and a proposal cannot remove a unit a
    barcode uses (409).
  - **Events:** `ItemChanged` (aggregate `<owner>/<sku>`) and `PartnerChanged`, full state, with no facility in the
    envelope.
  - **Changes from the plan text above:**
    - **A partner's service calendar** is a list of weekly windows (day, opens, closes, as `HH:mm`) in the partner's
      time zone. Holidays wait for a spec section.
    - **Units of measure are codes the tenant chooses** (`EA`, `CS`, `PL`, …), each a whole number of base units.
  - **Known gap, as in section 5:** the scope projection starts empty. Locally, re-set the maintainer's and
    approver's scopes after the master-data queue is imported.
  - **Local stack:** schema `rollingstone_masterdata` with `rs_masterdata_app` and `rs_masterdata_migrator`; queue
    `rollingstone.access.events.masterdata` with its dead-letter queue; the properties file; `masterdata-api.sh`,
    which signs in a named persona. `setup.sh keycloak` now also creates the `maintainer` and `approver` personas,
    resets each persona's password to the one in `infra/keycloak/.generated/<tenant>-users.env` (rendering keeps
    passwords already generated), clears any lockout, and proves every persona signs in (`signin_check.py`).

### 3.5 Changes to `rollingstone-inventory-service` (MAP row 8; WMS §06 "Balance identity")
- Moves to the messaging starter (2.1) with no behavior change.
- Keeps its own projections of locations, items and inventory owners.
- **Receipts are refused (422)** for an unknown, blocked or inactive location; an unknown or inactive item; an unknown owner; or a warehouse that doesn't match the location.
- Availability reads are filtered by facility and owner scope (2.3).

---

## 4. Angular portal: `ui/rollingstone-portal` (WMS §02, §20; FEDRAMP §4, §5; DEV-06)

- **Stack:** Angular 22 (standalone components, signals), Angular Material and CDK. Fonts and icons are bundled: **no CDN or third-party calls**.
- **Sign-in:**
  - Authorization Code + PKCE S256 with `keycloak-js` 26.x (Keycloak's own adapter);
  - tokens held in memory only, never in local or session storage; refresh tokens rotate (template setting);
  - 15-minute idle sign-out, 8-hour maximum (DEV-06);
  - the organization-key landing page (D5).
- **Local API path:** the dev-server proxy maps `/api/<service>` to each service, as the gateway will in 3b. Services keep CORS off.
- **Security headers:** strict CSP (no `unsafe-inline` or `unsafe-eval`), Trusted Types, `frame-ancestors 'none'`, no-referrer.
- **Screens:**

| Screen | Who sees it |
|---|---|
| Home: tenant, my roles, my scopes | everyone |
| Warehouses: hierarchy tree, location grid with filters, bulk generation, block/unblock | tenant administrator (edit); scoped supervisors (read) |
| Items and partners: lists, detail, edit | master-data roles (edit); everyone in scope (read) |
| Approvals inbox: pending master-data changes | `master-data-approver` |
| Inventory availability: by warehouse, item, location | scoped roles |
| Users and access: roles and scopes per user, disable | tenant administrator |

- **Navigation follows roles and scopes for convenience only.** The services enforce everything; the end-to-end tests call the APIs directly to prove hidden screens are also refused.
- **Accessibility (proposal, not in the specs):** WCAG 2.1 AA, since federal users need Section 508; checked with axe in the end-to-end tests.
- **Tests:** unit tests with the Angular CLI's runner; **Playwright** end-to-end tests against your local native stack (I run them; Playwright downloads its browsers once, as a dev tool).

---

## 5. Local runbook additions
- `infra/local/native/setup.sh` gains steps:
  - `rabbitmq`: the new exchanges, streams, consumer queues and per-service users (the step already exists since DEV-13);
  - `platform`: platform realm and the master-realm provisioner client;
  - schemas and users for the four new services;
  - keys for every service (D7).
- **Tenant realms are provisioned, not imported.** After `setup.sh platform`, you provision `tenant-a` and `tenant-b` with `tenant-api.sh`. Your existing imported realms are replaced (`ROLLINGSTONE_REPLACE_REALMS=1`).
- `.run/` configurations for each service and the portal (`npm start`).
- README: start order, ports table, the checkpoint walkthrough.
- **Personas (section 6):** each tenant realm has the synthetic users `controller`, `supervisor`, `picker`,
  `maintainer` and `approver`. Their passwords stay in `infra/keycloak/.generated/<tenant>-users.env`; `setup.sh
  keycloak` keeps Keycloak in step with that file and checks every sign-in before it reports success.

---

## 6. Acceptance criteria

| # | Criterion | Proven by |
|---|---|---|
| AC1 | Provisioning creates a working realm from the template; re-running it is a no-op; a failure before activation leaves no realm behind | tenant-service ITs (Testcontainers Keycloak) |
| AC2 | Services trust a new tenant's issuer only after `TenantActivated`, and stop trusting it after `TenantSuspended`; unknown issuers are refused before any JWKS fetch | security starter and service ITs |
| AC3 | Platform tokens are refused by every tenant endpoint; tenant tokens are refused by platform endpoints | ITs in every service |
| AC4 | Cross-tenant negative tests for every repository and endpoint of the four new services (404) | `rollingstone-tenant-test` kit |
| AC5 | A supervisor scoped to WH1 gets 404 for WH2's warehouses, locations and availability, and lists show only WH1 | policy starter and service ITs |
| AC6 | A scope change or user disable takes effect in every service within the measured event lag; disabled users lose their sessions | ITs |
| AC7 | Nobody changes their own roles or scopes; the access service cannot manage clients in any realm | access ITs; `KeycloakRealmIT` |
| AC8 | Sensitive master-data changes take effect only after approval by a different person with the approver role | masterdata ITs |
| AC9 | Bulk generation of 10,000 locations completes atomically; codes are unique per warehouse | facility ITs |
| AC10 | Inventory refuses receipts for unknown, blocked or inactive locations and items | inventory ITs |
| AC11 | Consumers are idempotent (duplicate events ignored); an event with an unknown tenant goes to the dead-letter queue and is audited; each service's broker user can do only what the topology grants (permissions tests) | messaging starter ITs |
| AC12 | Every write is audited with subject, tenant, action, resource, decision, policy version and outcome; no tokens or passwords in logs | audit assertions; log scan |
| AC13 | The portal signs in with PKCE S256, holds tokens only in memory, signs out after 15 idle minutes, and sends the CSP headers | Playwright |
| AC14 | The checkpoint walkthrough (top of this plan) works end to end | Playwright, then your checkpoint |
| AC15 | BC-FIPS approved-only mode in every service, including `java -jar` | `PackagedJarFipsIT` per service |

---

## 7. Build order (one commit per section, each citing its sections)
1. Messaging starter; inventory moved onto it; broker topology for the new contexts.
2. Keycloak: template additions, platform realm, provisioner, JWKS URL keys (D7).
3. Tenant service with provisioning; issuer allowlist from the registry.
4. Policy starter and access service.
5. Facility service.
6. Master-data service with dual approval.
7. Inventory projections and receipt validation.
8. Angular portal.
9. Playwright end-to-end tests, runbook and README; then your checkpoint.

## 8. Out of scope (later phases)
- **Phase 3b:** audit service, compliance service, API gateway, C10 (exchange and vhost layout), entitlement reviews, JIT elevation, Keycloak admin-event drift detection and reconciliation (DEV-12).
- **Later:** facility rules versioning (Phase 4), tiers other than Standard, tenant deprovisioning and data deletion, the RF app (Phase 7), green CI and branch rules, cloud deployment.

## Revision log

| Date | Change |
|---|---|
| 2026-12-10 | Created. Proposed for approval with decisions D1–D7. |
| 2026-12-10 | DEV-13: RabbitMQ replaces Kafka (deltas, entry conditions, ports, §2.1, §2.2, §5, AC11, build order). The policy-engine ADR in D2 is renumbered ADR-0006, since ADR-0005 now records the broker design. Node and RabbitMQ installs avoid Homebrew (Intel Mac). |
| 2026-12-10 | Approved. Decisions D1–D7 recorded in §0 (D6: Keycloak stays 26.2.5). Node 24.24.0 installed. |
| 2026-12-10 | Section 1 built: `rollingstone-messaging-starter`, inventory moved onto it, topology and users for the tenant, access, facility and master-data contexts. Stream replay moved to section 3. |
| 2026-12-10 | Section 2 built (§2.4): template version 2, platform realm, provisioner, service keys by JWKS URL at `/actuator/jwks`. Changes from the plan text and the Keycloak 26.8/26.2.5 findings are recorded in §2.4. |
| 2026-12-10 | Section 3 built (§2.2, §3.1): tenant service with provisioning, the issuer allowlist from the tenant stream, platform paths. Changes from the plan text are recorded in §3.1. |
| 2026-12-11 | Section 4 built (§2.3, §3.2): policy starter and access service; tenant service cross-tenant gate and step key. Changes from the plan text are recorded in §2.3 and §3.2. |
| 2026-12-11 | Section 5 built (§3.3): facility service. Provisioning step 7 gives the first administrator scope `ALL`, replacing baseline facility configuration (§3.1); template version 3 (§2.4); `@policy.entireFacility` (§2.3); batch event append (§2.1). Known gap: the scope projection of a later service starts empty. |
| 2026-12-11 | Section 6 built (§3.4): master-data service with dual approval; maintainer decisions recorded there. Tenant-level scope and `rollingstone-policy-3` (§2.3); provisioning step 8 `RESTRICT_DEFAULT_ROLE` (§3.1); personas and password sync (§5). |

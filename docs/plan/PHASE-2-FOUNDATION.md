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

## 0. Entry conditions: findings (verified 2026-12-09)

*Status:* Section 0 is complete. The three decisions in **§0.6** were made on 2026-12-09 and are recorded. Section 1 is waiting for the tooling in §0.3. The sources were read on 2026-12-09 and are listed in **§0.7**.

### 0.1 G18: BC-FIPS certificate #4743 and the Java version
| Fact | Finding | Source |
|---|---|---|
| Module | **BC-FJA (Bouncy Castle FIPS Java API) 2.0.0**, Legion of the Bouncy Castle Inc. | [S1] |
| Standard and status | **FIPS 140-3**, Level 1, software module. **Active**. Validated 2024-07-29; **sunset 2029-07-28** | [S1] |
| Tested configurations | Java SE Runtime Environment **v8, v11, v17** on VMware Photon OS 4.0, and **v21** on VMware Photon OS 5.0. All on VMware ESXi 8.0, Dell PowerEdge R650, Intel Xeon Gold 6330 | [S1] |
| Caveat | "When operated in approved mode. No assurance of the minimum strength of generated SSPs (e.g., keys)." | [S1] |
| **Is Java 25 listed?** | **No.** | [S1] |
| **Newest Java LTS listed** | **Java 21** | [S1] |

**Result under DEV-01:**
- Java 25 is **not approved**. The DEV-01 fallback applies, so **Rollingstone services use Java 21 LTS**.
- Spring Boot 4.1 supports this. The current 4.1 documentation, for **Spring Boot 4.1.3**, requires Java 17 or later, supports up to Java 27, and requires Spring Framework 7.0.11+ and Maven 3.6.3+ [S8].
- The build sets `java.release = 21`.

**Related findings that need a decision (see §0.6, item 1):**
- **Certificate #4743 covers BC-FJA 2.0.0 only.**
  - The newer **BC-FJA 2.1.1** is under **certificate #4943**: FIPS 140-3, Active, marked **"Interim Validation"**. The NIST page read on 2026-12-09 shows a sunset of 2030-01-16, while other listings show 2027-01-16. Its tested configurations are Java **8, 11, 17 and 21** on Ubuntu 22.04 LTS, with and without PAA [S2].
  - **Java 25 is not listed on #4943 either**, so the Java 21 result holds whichever certificate is chosen.
- **Keycloak's FIPS guide calls for bc-fips 2.1.3**, together with bctls-fips 2.1.25, bcpkix-fips 2.1.13 and bcutil-fips 2.1.8 [S4]. Version 2.1.3 is neither the 2.0.0 of #4743 nor the 2.1.1 listed on #4943.
  - Whether 2.1.3 is covered by #4943, whose history shows updates on 2025-11-14 and 2026-11-10, is **not confirmed (Verify)**.
- **Keycloak's runtime.** The guide states that Keycloak's FIPS integration "is tested with OpenJDK 25, but BC-FIPS is not officially validated with it", and recommends **OpenJDK 21** [S4]. The federal Keycloak therefore also runs on Java 21.
- **Operating environment.** Both certificates list specific test platforms: Photon OS for #4743, Ubuntu 22.04 for #4943. Running on our container base images relies on the operational-environment porting rules of the FIPS 140-3 Implementation Guidance. **Confirm the approach with the 3PAO** and record it in the crypto inventory.

### 0.2 Keycloak 26.x: version, MySQL 8.4, DPoP and FIPS strict mode
| Item | Finding | Effect on Rollingstone | Source |
|---|---|---|---|
| Latest release | **26.8.2** is the latest server version on the downloads page | Pin **26.8.2** by image digest (DEV-01 "latest 26 patch") | [S3] |
| **MySQL 8.4** | **Supported.** MySQL is "Tested Version 8.4; Supported Versions 8.4 (LTS), 8.0 (LTS)". Versions not listed are not supported. | Keycloak's database can be MySQL 8.4 LTS, matching DEV-01. The §0 Verify item is **closed**. | [S5] |
| MySQL settings Keycloak requires | `sql_generate_invisible_primary_key = OFF` (otherwise migrations fail with error 1068); `binlog_format = ROW` (not `STATEMENT`); charset `utf8mb4` (e.g. `utf8mb4_unicode_ci`); `db-pool-max-lifetime` a few minutes below any explicit `wait_timeout`; JDBC TLS stores with a `file://` prefix | Add to the MySQL configuration for the Keycloak schema (Section 4) | [S5] |
| **DPoP** | **Officially supported since 26.4** (preview since 23.0.0). Enforcement is per client with the **"Require DPoP bound tokens"** switch. Without it, proofs are verified and the thumbprint is added, but binding is not enforced. Public clients are supported, and 26.4 added the option of binding only refresh tokens for public clients. Some Keycloak docs still say "preview" (Red Hat issue RHBK-4218). | `rollingstone-rf` turns on "Require DPoP bound tokens" for **both** access and refresh tokens (DEV-05). The §0 Verify item is **closed**. Re-check the setting on 26.8.2 when building the realm template. | [S6], [S7] |
| **FIPS mode: options** | `--features=fips` (non-strict by default); **`--features=fips --fips-mode=strict`** for BC-FIPS approved mode. The startup log should show the `KC` provider in "Approved Mode". | Federal Keycloak: strict mode | [S4] |
| FIPS: jars | Keycloak does **not** ship BC-FIPS. Add bc-fips 2.1.3, bctls-fips 2.1.25, bcpkix-fips 2.1.13 and bcutil-fips 2.1.8 to `providers/`. kcadm/kcreg also need jars in `bin/client/lib/`. | `infra/keycloak/Containerfile` adds them (§0.6, item 1) | [S4] |
| FIPS: operating system | Run on a **FIPS-enabled host**, typically RHEL/Fedora with FIPS enabled at install (`fips-mode-setup --check`). Tested on RHEL 8/9 and ubi8/ubi9. **Containers inherit FIPS mode from the host.** Compliance is not guaranteed on non-RHEL or non-FIPS platforms. | Federal Kubernetes nodes **and** the CI runners for the FIPS integration job must be FIPS-enabled RHEL hosts. A macOS Docker VM cannot provide this, which confirms the local non-FIPS exception. | [S4] |
| FIPS: keystores | Strict mode requires **BCFKS** keystores and truststores. JKS and PKCS12 are not supported in strict mode, including for realm `java-keystore` providers and client keystores. | All Keycloak keystores are BCFKS | [S4] |
| FIPS: passwords | Strict mode requires passwords of **≥ 14 characters** for PBKDF2 (112 bits), or `max-padding-length = 14`. **Argon2 (the default since Keycloak 25) is not supported.** | The realm template sets `hashAlgorithm(pbkdf2-sha512)` and `length(14)` as the minimum; agency parameters may raise it. This replaces the "agency parameter" placeholder in §3.2. | [S4] |
| FIPS: algorithms | RSA ≥ 2048 bits for realm, client and IdP keys. HMAC keys ≥ 112 bits. JWE `RSA1_5` disallowed; `RSA-OAEP` and `RSA-OAEP-256` remain. | The plan's RSA ≥ 3072 complies. `private_key_jwt` needs no HMAC secrets (DEV-04). | [S4] |
| FIPS: limitations | SAML needs the `XMLDSig` provider in `java.security`. Kerberos is disabled on FIPS platforms when `SunJGSS` is not available. TLS certificates need a Subject Alternative Name. | Agency SAML federation (DEV-10) needs the XMLDSig configuration. No Kerberos. All certificates carry SANs. | [S4] |
| Standard named | The Keycloak guide is titled "FIPS 140-2 support". It does not mention 140-3. | Record the gap between the guide and the FIPS 140-3 certificates in the crypto inventory, and raise it with the 3PAO. | [S4] |

### 0.3 This machine (checked 2026-12-09)
| Tool | Found | Needed for | Status |
|---|---|---|---|
| OS / CPU | macOS 15.8.3, **x86_64** (Intel) | All sections | OK |
| Java | `java -version`: **OpenJDK 21.0.6** (Homebrew, `JAVA_HOME=/usr/local/opt/openjdk@21`); also Amazon Corretto 21.0.6 | Sections 1, 2, 5 (Java 21 per §0.1) | **Usable.** Update to the latest 21.0.x patch: 21.0.6 dates from January 2025. |
| Maven | `mvn -v`: **Apache Maven 3.9.9** (Boot 4.1 requires 3.6.3+) | Sections 1, 2, 5 | OK. The repo will add the Maven Wrapper (`./mvnw`) so CI and developers share one pinned version. |
| Docker | **Docker 27.5.1**; **Docker Compose v2.32.4-desktop.1** | Section 4 (local stack); Sections 2 and 5 (Testcontainers) | Installed, but the **daemon is not running** ("Cannot connect to the Docker daemon"). **Start Docker Desktop** before Section 2 tests. |
| uv | **Not installed** (`uv: command not found`) | Section 1 (`agents/` workspace); Section 4 CI build job | **Missing**: install uv |
| Python | Python 3.14.6 | Section 1 (`agents/`) | Present. The Python version is pinned in `agents/pyproject.toml` when Section 1 starts. |
| git | 2.39.5 (Apple); repository initialised | All | OK |
| Commit signing | `commit.gpgsign` not set; no signing key; `gpg` not installed; `ssh-keygen` available | FEDRAMP §13 "signed commits" (Section 4 repository settings) | **Missing**: configure SSH commit signing (`gpg.format ssh`) |
| gitleaks | **Not installed** | Section 4 (runs in CI; locally as a pre-commit hook) | **Missing locally**. Recommended before the first commit of code. |
| Trivy, Grype | **Not installed** | Section 4 (CI scans) | Optional locally; they run in CI |
| Podman | Not installed | — | Not needed (Docker is used) |
| FIPS-enabled Linux host | Not available locally | Section 4 FIPS integration job | Expected: runs on FIPS-enabled RHEL GitLab runners (§0.2) |

**Missing for Sections 1–5, in order of need:**
1. Start the Docker daemon (Docker Desktop).
2. Install **uv**.
3. Configure **SSH commit signing**.
4. Install **gitleaks** for a local pre-commit hook.
5. Update to the latest **OpenJDK 21.0.x** patch.
6. Optionally, install Trivy and Grype locally.

None of these are installed automatically; you install them.

### 0.4 G15: which realm issues service-to-service tokens (proposal)
**Constraints:**
- Tenant context comes only from the validated token, via the realm of the issuer (DEV-03).
- No shared client secrets: `private_key_jwt` only (DEV-04).
- Keycloak's officially supported **standard token exchange (v2) works only within one realm**. Cross-realm and external exchange exist only in the **legacy, deprecated preview** [S9]. Phase 2 does not use preview features in the federal environment.

**Proposal: two kinds of workload token.**
1. **Tenant-scoped calls use the tenant's own realm.**
   - Each service that calls others has a confidential workload client, `rollingstone-<service>-client`, **in every tenant realm**.
   - The client uses `private_key_jwt` with a **JWKS URL** that points at that service's key set inside the boundary. Each service has one key pair, and rotation happens in one place.
   - `rollingstone-tenant-service` creates these clients when it provisions a realm (WMS §14 "Provisioning").
   - The issued token's issuer **is** the tenant realm, so DEV-03 validation and tenant derivation work unchanged.
   - **On behalf of a user,** the caller exchanges the user's token for one with the downstream audience using **standard token exchange within the same realm**. The token keeps the user's subject, and the caller's identity is recorded (FEDRAMP §4 "OAuth2", §12 "REST and services").
   - **Scheduled jobs** use the service's own workload client in the tenant's realm and record the initiating identity. Human tokens are never persisted (FEDRAMP §12 "Scheduled jobs").
   - **Jobs that span tenants**, such as billing aggregation, run **once per tenant** with that tenant's token. No token ever covers more than one tenant.
2. **Tenant-agnostic platform calls use a single platform realm.**
   - **`rollingstone-platform`**, one per environment, issues tokens only for platform operations that have no tenant: realm provisioning by the tenant service, compliance collectors (FEDRAMP §19), and audit-pipeline health.
   - Its tokens carry **no `tenant` claim**. Tenant-scoped endpoints reject them, because `TenantContext` fails closed (DEV-02).
   - Only platform endpoints trust its issuer.

**Why:**
- It keeps the DEV-03 rule that the tenant comes from the issuer, with no exceptions.
- It uses only GA Keycloak features.
- It avoids any token that can act across tenants.

**Cost:**
- Number of clients = calling services × tenants. This makes the realm-count and client-count load test in DEV-03 more important.
- Realm provisioning must be automated from day one.

**Rejected alternatives:**
- **A single platform realm for all workload tokens.** The tenant would have to travel as a claim or header from a non-tenant issuer, which breaks DEV-03, or would need cross-realm exchange, which is a deprecated preview.
- **Keycloak Organizations.** DEV-03 already chose realm-per-tenant.

**Accepted 2026-12-09 as DEV-12.** G15 is closed. An added constraint makes per-tenant workload clients **generated only by automation from the realm template**, with a prevent/detect/respond drift control (see DEV-12).

### 0.5 Items unchanged from the original Section 0
- **C10, topic granularity:** still open. Phase 2 publishes to one shared per-environment topic, `rollingstone.inventory.events.v1`, with the tenant in the event envelope (WMS §17). This is provisional and recorded in an ADR.

### 0.6 Decisions (made 2026-12-09, recorded)
1. **BC-FIPS module: option (a).**
   - Services use **BC-FIPS (BC-FJA) 2.0.0** under **certificate #4743**, which is non-interim with a 2029 sunset.
   - Rollingstone does **not** depend on interim certificates, so #4943 (BC-FJA 2.1.x) is excluded.
   - Keycloak moves to 2.1.x only once a non-interim certificate covers the version it requires.
   - Recorded in **DEV-01** (amended).
   - **Consequence:** the federal Keycloak in FIPS strict mode has no permitted BC-FIPS version yet, because its guide asks for 2.1.3. This is tracked as **G21**.
   - **Impact on this plan:** the "FIPS-mode Keycloak" in the Section 4 integration stage, and the federal image in Section 3, are **blocked by G21**. Until G21 is resolved, CI integration tests run Keycloak in non-FIPS mode. The services under test still run BC-FIPS 2.0.0 in approved-only mode.
2. **G18 closed with Java 21 LTS.**
   - Recorded in **DEV-01**, CLAUDE.md, WMS §20 (revision **R4**) and the gap analysis.
   - In this plan, `java.release = 21`, for services and for the federal Keycloak.
3. **G15 closed as DEV-12.**
   - Per-tenant workload clients live in each tenant's realm, and tenant-less platform calls use a `rollingstone-platform` realm.
   - Workload clients are **generated only by automation from the realm template**.
   - Drift control:
     - **Prevent:** only the provisioning service account can manage clients.
     - **Detect:** admin events raise real-time alerts, and `rollingstone-compliance-service` runs a scheduled reconciliation.
     - **Respond:** drift opens an incident, the template is re-applied, and unknown clients are disabled.
4. **Tooling** (§0.3) is being installed by the user: Docker daemon, uv, SSH commit signing, gitleaks, and a JDK 21.0.x patch update. **Section 1 starts after the go-ahead.**

### 0.7 Sources (read 2026-12-09)
- **[S1]** NIST CMVP, Certificate #4743 (BC-FJA 2.0.0): https://csrc.nist.gov/projects/cryptographic-module-validation-program/certificate/4743
- **[S2]** NIST CMVP, Certificate #4943 (BC-FJA 2.1.1, interim): https://csrc.nist.gov/projects/cryptographic-module-validation-program/certificate/4943
- **[S3]** Keycloak downloads (latest 26.8.2): https://www.keycloak.org/downloads
- **[S4]** Keycloak, "FIPS 140-2 support" server guide: https://www.keycloak.org/server/fips
- **[S5]** Keycloak, "Configuring the database" (supported databases): https://www.keycloak.org/server/db
- **[S6]** Keycloak blog, "Official Support for DPoP in Keycloak 26.4": https://www.keycloak.org/2025/10/dpop-support-26-4
- **[S7]** Red Hat issue RHBK-4218 (docs still label DPoP as preview): https://issues.redhat.com/browse/RHBK-4218
- **[S8]** Spring Boot 4.1 system requirements (documents 4.1.3): https://docs.spring.io/spring-boot/4.1/system-requirements.html
- **[S9]** Keycloak, "Configuring and using token exchange" (standard v2 is same-realm only; legacy is a deprecated preview): https://www.keycloak.org/securing-apps/token-exchange, and the 26.2 announcement https://www.keycloak.org/2025/05/standard-token-exchange-kc-26-2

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
- Not exercised by the slice, but built and unit-tested. Workload clients follow DEV-12.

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
| `rollingstone-<workload>-client` | Confidential | Service account; client authenticator **Signed JWT (`private_key_jwt`)** only; no client secret (DEV-04); one per calling service in each tenant realm, generated only by automation (DEV-12) | Test realms only |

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
- service-to-service calls (DEV-12 applies once they start)
- the RF client and badge + PIN authenticator (DEV-06, G17)
- facility, zone and owner scope checks (G8; needs `rollingstone-access-service`)
- chatbots and AI employees (G1, G2, G19; DEV-11)
- Helm charts and deployment
- OpenTelemetry tracing beyond Actuator health and metrics

**Phase 3 candidates:**
- decide C10 and resolve G21 (Keycloak FIPS module)
- build `rollingstone-audit-service`, `rollingstone-access-service` and `rollingstone-tenant-service` (MAP rows 24, 2, 1; FEDRAMP §22 Q1–Q2)
- extract the crypto starter, and add the REST-client and messaging starters (FEDRAMP §5 "Reusable Maven artifacts")
- make AC11 a gate

## Revision log

| Date | Change |
|---|---|
| 2026-12-09 | Created. Proposed for approval. |
| 2026-12-09 | Section 0 completed: verified findings for G18 (Java 21), Keycloak 26.8.2 (MySQL 8.4, DPoP, FIPS strict), machine toolchain, and the G15 proposal. Four decisions are open (§0.6). |
| 2026-12-09 | §0.6 decisions recorded: BC-FIPS 2.0.0 (#4743) with no interim certificates (DEV-01, G21); Java 21 LTS (G18 closed; WMS R4); DEV-12 workload realms with automation-only clients and drift control (G15 closed). FIPS-mode Keycloak in CI is blocked by G21. |

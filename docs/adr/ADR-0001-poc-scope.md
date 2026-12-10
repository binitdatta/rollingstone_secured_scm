# ADR-0001: POC scope

> **Status:** Accepted · **Date:** 2026-12-09 · **Product:** Rollingstone
> **Implements:** DEV-01, DEV-02, DEV-03, DEV-04, DEV-05, DEV-07, DEV-10, DEV-11, DEV-12; FEDRAMP §4, §5, §7, §8, §9, §10, §13, §14, §18; WMS §14, §15, §20, §23
> **Affects:** `CLAUDE.md`, `docs/plan/PHASE-2-FOUNDATION.md`, `docs/analysis/spec-gap-analysis.md` (G2, G21)

## Context
- The specs (WMS, FEDRAMP) and `DEVIATIONS.md` describe a production SaaS that would be authorized at FedRAMP Moderate.
- Several of their requirements depend on things a single engineering effort cannot obtain or does not need to prove the engineering:
  - an AWS GovCloud (US) account
  - a self-managed GitLab inside the boundary
  - signed CA-3 interconnection agreements
  - confirmations from a 3PAO
  - a FIPS-validated BC-FIPS version for Keycloak's strict mode (G21)
- Without a scope decision, these items would block work on controls that can be built and demonstrated today.

## Decision

### 1. What Rollingstone is
- Rollingstone is an **advanced demonstration (POC) of FedRAMP-grade SaaS engineering**.
- It is **not an ATO submission**. Nothing produced here is presented as an SSP, an authorization package, or evidence of an authorization.
- **The target architecture does not change.** The specs and DEV-01 to DEV-12 still describe production. This ADR decides what the POC builds now and what is deferred.
- **Synthetic data only.** The POC never processes real customer, agency, CUI or personal data. All tenants, users, items and orders are generated test data.

### 2. Controls that are built and demonstrated
Every technical control is implemented for real and proven by automated tests, not mocked or described.

| Control | Source | How the POC demonstrates it |
|---|---|---|
| Tenant isolation without database RLS | DEV-02; FEDRAMP §8; WMS §14 "Isolation" | Hibernate tenant filter, resource checks, `@TenantScopedSqlAccess`, cross-tenant tests with a CI coverage gate |
| Keycloak realm-per-tenant, multi-issuer validation | DEV-03 | Two or more tenant realms rendered from one template; unknown issuers rejected before any JWKS fetch |
| `private_key_jwt` machine authentication, automation-only workload clients | DEV-04, DEV-12 | Generated key pairs, no client secrets; workload clients created only from the realm template |
| DPoP sender-constrained tokens | DEV-05; FEDRAMP §4 | `rollingstone-rf` requires DPoP-bound tokens; services validate `cnf.jkt` |
| Centralized audit | FEDRAMP §10; WMS §15 "Audit" | Audit outbox in the business transaction, relay, failure alerting, redaction tests |
| BC-FIPS approved-only mode in services | DEV-01; FEDRAMP §7 | BC-FIPS 2.0.0 (certificate #4743) on Java 21; startup fails outside approved-only mode; crypto inventory generated |
| Supply-chain scanning | FEDRAMP §13, §14 | gitleaks, Semgrep, SpotBugs, SBOMs, Grype, Dependency-Check, pip-audit, Trivy, image signing, exceptions file |
| Agent authorization | FEDRAMP §18; WMS §15 "Separation of duties", §23 "AI assistant" | Agent identities as Keycloak clients with `actor_type = ai`, scoped tools, deterministic validation, human approval, no self-approval, audit of model, tool and action. AI employees still need the G1 decisions first. |

### 3. Items that do not block the POC
Each item below is documented where it applies as **"Production: …"**, stating what would change.

| Item | POC does | Production: what would change |
|---|---|---|
| **AWS GovCloud (US)** | Runs on developer machines (Docker Compose) and GitHub-hosted CI runners. There is no cloud deployment in Phase 2. | Federal environment in US authorized regions with dedicated accounts, clusters, Keycloak, MySQL, RabbitMQ (DEV-13), Redis, Temporal, keys, logs and backups (DEV-07). Bedrock in GovCloud for AI (DEV-11). |
| **Self-managed GitLab** | **GitHub Actions** on `github.com/binitdatta/rollingstone_secured_scm` (§5) | Self-managed GitLab inside the boundary, with self-hosted FIPS-enabled runners, its own registry and KMS-held signing keys (DEV-07). The pipeline stages carry over one for one. |
| **Two-person review** | The GitHub ruleset on `main` requires **0 approving reviews** while the repository has a single maintainer, because GitHub does not let an author approve their own pull request. Every other branch rule stays (§5). | Every change needs an approving review from a second person who is not the author, enforced by the federal GitLab's protected-branch rules, before merge (FEDRAMP §13 "Source and build"). |
| **CA-3 interconnection agreements** | Partner, carrier and agency connections are **simulated** with test doubles. Each one gets a **draft** CA-3 record (parties, data, direction, protocol, authentication, owner) from a template. | Signed CA-3 agreements for every customer, agency, carrier, SFTP partner and agency IdP connection before it is enabled (DEV-07, DEV-10). |
| **Assessor (3PAO) confirmations** | Recorded as open questions next to the control they affect, for example FIPS operating-environment porting (DEV-01) and badge + PIN as MFA (DEV-06, C5). The POC follows the stricter reading. | Each question is answered by the 3PAO, and the answer is recorded before the control is claimed. |
| **FIPS-mode Keycloak (G21)** | Keycloak 26.x runs in **non-FIPS mode** in the local stack and in CI. The services under test still run BC-FIPS 2.0.0 in approved-only mode. Realm settings that strict mode requires (PBKDF2 with a minimum length of 14, RSA keys, no `RSA1_5`) are applied anyway, so the realms are strict-mode ready. | Keycloak in FIPS strict mode on FIPS-enabled RHEL hosts with BCFKS keystores, once G21 is resolved with a non-interim certificate (DEV-01). |

**Also implied by this scope** (not in the list above; recorded so they are not missed):

| Item | POC does | Production: what would change |
|---|---|---|
| FIPS OpenSSL in MySQL, Python and Redis | Stock container images, not in FIPS mode | Validated OpenSSL 3 FIPS provider on FIPS-enabled hosts (FEDRAMP §7) |
| Secret manager and workload identity | A bootstrap script generates local credentials and keys into git-ignored files. Nothing secret is committed, and gitleaks runs on every change. | External secret manager and KMS with workload identity (FEDRAMP §9; DEV-04) |
| Kubernetes, network policy, service accounts | Not deployed in Phase 2 | Per-service k8s service accounts, default-deny network policy, private admin plane (FEDRAMP §9) |

### 4. AI model provider
- **Abstraction.** Chatbots and agents call models only through a Rollingstone **model-provider interface** in the Python package `rollingstone_model`. Business and agent code never imports a vendor SDK directly.
- **Implementations, selected by configuration** (`ROLLINGSTONE_MODEL_PROVIDER`):

| Value | Implementation | Status |
|---|---|---|
| `anthropic` | Anthropic API through the official `anthropic` Python SDK | **POC default** for running the chatbot |
| `bedrock-govcloud` | Anthropic Claude on Amazon Bedrock in AWS GovCloud (US) | **Stub.** Configuration is validated; any call fails with a clear "not implemented in the POC" error. |
| `fake` | Deterministic scripted responses | Used by all automated tests. **CI makes no live model calls.** |

- **Rules for every provider:**
  - **No silent fallback.** An unknown or misconfigured provider fails at startup. In particular, `bedrock-govcloud` never falls back to `anthropic`.
  - The model ID is pinned in configuration.
  - **Every model call is audited** with provider, model, tool and action, through the audit package (FEDRAMP §10, §18).
  - The agent loop and tools run in Rollingstone code. Managed Agents is not used (DEV-11).
  - The POC uses only model capabilities that **both** providers offer, so the Bedrock implementation can replace the Anthropic one without changes to agent code. Any provider-specific feature needs an ADR.
- **The Anthropic API key:**
  - It is supplied at runtime from the environment or a git-ignored secret file, and is never committed.
  - Without a key, the stack still runs, and the chatbot uses the `fake` provider or stays disabled.
- **Outbound call exception.** The Anthropic API is the **only** outbound third-party call the POC allows. It is allowed only from chatbot and agent workloads, and only through the abstraction. Prompts contain synthetic data only (§1).
- **Production:** `bedrock-govcloud` is implemented and becomes the only allowed value in the federal environment, under every DEV-11 rule (private path, FIPS endpoints, per-workload IAM role, model ARN allowlist, no static keys). The `anthropic` implementation and its outbound call are removed from federal configuration.

### 5. CI: GitHub Actions
- **Repository:** `github.com/binitdatta/rollingstone_secured_scm`. GitHub Actions replaces GitLab CI in the Phase 2 plan.
- **Stages:** validate, build, integration, SAST, SCA and SBOM, and package, with the same gates as before (FEDRAMP §13, §14).
- **Hardening:**
  - Workflow `permissions` are least privilege: `contents: read` by default, with write scopes only in the job that needs them.
  - Third-party actions are pinned to a full commit SHA.
  - There are no `pull_request_target` triggers that run untrusted code.
- **Images:**
  - Images go to GitHub Container Registry.
  - They are signed with Cosign **keyless** signing through GitHub OIDC, and carry SBOM and provenance attestations.
- **Branch rules (GitHub ruleset on `main`):**
  - Changes reach `main` only through pull requests.
  - All CI jobs must pass.
  - Commits must be signed.
  - No force pushes or deletions.
  - **0 required approving reviews** while there is a single maintainer.
- **Production:**
  - The federal pipeline signs with a KMS-held key, in a registry inside the boundary.
  - **Two-person review is required**: every change is approved by someone other than its author before merge (§3).

### 6. Local stack and tests
- **One-command local stack.** Docker Compose runs MySQL 8.4 and Keycloak 26.x, with tenant realms imported at startup, so anyone can clone the repository and run it.
  - Prerequisites: Docker, JDK 21 and uv.
  - Images are pinned by digest.
  - Realms are rendered from the versioned template into a git-ignored directory, because they carry generated test-user credentials.
- **Tests** use **Testcontainers** with the same pinned images. They do not depend on the Compose stack being up.

## Consequences
- **Work never waits** on GovCloud, GitLab, CA-3 agreements, assessors or G21.
- **Production gaps are explicit.** Each one is a "Production: …" note next to the control it affects, so the path to production is a list of known changes rather than a rediscovery.
- **AI security is narrower in the POC.** It relies on synthetic data and on the provider abstraction until the Bedrock implementation exists. The outbound Anthropic API call is a deliberate POC-only exception to the CLAUDE.md boundary rule.
- **Presentation.** Documentation and the README state that Rollingstone is a demonstration and is not FedRAMP authorized.

## Revision log
| Date | Change |
|---|---|
| 2026-12-09 | Created and accepted. |
| 2026-12-09 | Branch rules: 0 required approvals in the POC, all other rules kept; two-person review recorded as a production requirement (§3, §5). |
| 2026-12-10 | GovCloud row: the federal resource list names RabbitMQ instead of Kafka (DEV-13). |

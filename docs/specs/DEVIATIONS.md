# Rollingstone: Deviations and binding decisions

> **Product:** Rollingstone · **Status:** Authoritative, part of the `docs/specs/*.md` source of truth · **Cite as:** `DEV-NN`
> **Applies to:** `WMS_SaaS_Architecture_and_Design.md` (**WMS §NN**) and `FedRAMP_Supply_Chain_SaaS_Architecture.md` (**FEDRAMP §N**)

This file records where Rollingstone departs from the spec text (**Deviation**), and where the spec offers options or leaves a value
open and Rollingstone has fixed one (**Decision**).
- **Precedence:** where an entry here conflicts with the spec text, this file wins.
- **Changes:** entries are added or changed only by an explicit edit with a row in the revision log below.
- **Traceability:** each entry names the gap-analysis IDs (`docs/analysis/spec-gap-analysis.md`) that it resolves.
- **SSP:** deviations that weaken a spec-level control carry compensating controls, which must be reflected in the SSP control narratives (FEDRAMP §21).

## Summary

| ID | Type | Topic | Spec sections | Resolves | Date |
|---|---|---|---|---|---|
| DEV-01 | Deviation | Runtime and platform versions | WMS §20 | C11; C1 (version) | 2026-12-09 |
| DEV-02 | Deviation | Tenant isolation without database row-level security | WMS §02, §18, §20 (related: WMS §14 "Isolation", FEDRAMP §8 "Persistence") | C1 (isolation) | 2026-12-09 |
| DEV-03 | Decision | Keycloak topology and multi-issuer token validation | FEDRAMP §3, §4, §8; WMS §14, §15 | C10 (identity part only) | 2026-12-09 |
| DEV-04 | Decision | Machine-to-machine authentication | FEDRAMP §4, §12; WMS §15 | O2 | 2026-12-09 |
| DEV-05 | Decision | RF devices offline: local queue, DPoP on reconnect | WMS §13, §21; FEDRAMP §4 | C4 | 2026-12-09 |
| DEV-06 | Decision | Session limits and RF badge + PIN re-authentication | FEDRAMP §4; WMS §13 | C3 | 2026-12-09 |
| DEV-07 | Deviation + Decision | Full-scope federal boundary; separate commercial deployment | WMS §01, §14 (deviation); FEDRAMP §2, §3, §12 (decision) | C6, C9 | 2026-12-09 |
| DEV-08 | Decision | Service map, data ownership and the three monitoring concerns | WMS §02, §03, §18, §21, §23; FEDRAMP §10, §16, §19 | G4, G5 | 2026-12-09 |
| DEV-09 | Deviation | No Quarkus: all adapters are Spring Boot services | WMS §20 "Services" (amended, revision R3); FEDRAMP §5 | C7 | 2026-12-09 |
| DEV-10 | Decision | Separate hardened entry points for SFTP and agency SSO | FEDRAMP §2 "Perimeter", §4 "Federation", §12 "Partners"; DEV-07 | G20 | 2026-12-09 |
| DEV-11 | Decision | AI model provider: Anthropic Claude on Amazon Bedrock in AWS GovCloud (US) | FEDRAMP §18 "Models and data"; WMS §23 "AI assistant"; DEV-07 | G2 (provider only) | 2026-12-09 |

---

## DEV-01 Runtime and platform versions
**Type:** Deviation · **Sections:** WMS §20 "Services", "Data and workflow" · **Resolves:** C11, C1 (version)

- **Spec says (original PDF):** WMS §20 specifies "Java 21, Spring Boot 3.5+" for services and "PostgreSQL" for data.
  - The converted spec text now carries the versions below. See WMS revision notes R1 and R2.
- **Rollingstone uses:**
  - **Java 25 LTS** for all Rollingstone services. This is conditional on the BC-FIPS certificate check below.
  - **Spring Boot 4.1.x**, kept on the latest 4.1 patch and pinned through the Boot BOM. It brings **Spring Framework 7** and **Spring Security 7**. No other Boot line is allowed.
  - **MySQL 8.4 LTS**.
  - **Keycloak 26.x**, kept on the latest 26 patch.
- **Rationale:** these facts are confirmed as of 2026-12-09:
  - Spring Boot 3.5 open-source support ended on **June 30, 2026**. An unsupported line cannot meet the FEDRAMP §14 remediation timelines (RA-5, SI-2).
  - **MySQL 8.0** reached end of life in **April 2026**.
  - Java 25 is the current LTS and is supported by Boot 4.1.
- **Conditions:**
  - Patch currency is enforced through dependency scanning and the remediation SLAs in FEDRAMP §13 and §14.
  - The Java 25 rule applies to Rollingstone services. Keycloak runs on the JDK that its own FIPS documentation supports (FEDRAMP §7 "Keycloak").
  - The validated FIPS modules must be validated for the operating environments they actually run in (FEDRAMP §7), with no gaps between the module's certificate and the deployed runtime.
  - **Java 25 is approved only conditionally.**
    - It applies only if the tested configurations on the **BC-FIPS CMVP certificate #4743** include Java 25.
    - If they do not, Rollingstone services use the **newest Java LTS listed on that certificate**. Spring Boot 4.1 supports Java 17 and later, so the fallback stays within the Boot 4.1 line.
    - Until the certificate is checked and the result recorded in the cryptographic inventory (FEDRAMP §7 "Inventory"), the Java version is provisional. This is tracked as G18 (open).
    - The check is redone whenever a new BC-FIPS version or a new Java runtime is proposed.

## DEV-02 Tenant isolation without database row-level security
**Type:** Deviation · **Sections:** WMS §02 "Data plane", §18, §20 "Data and workflow" (related: WMS §14 "Isolation"; FEDRAMP §8 "Persistence") · **Resolves:** C1 (isolation)

- **Spec says:** the source design names PostgreSQL (WMS §02, §20) and "relational transactional stores" with tenant-aware keys (WMS §18). With PostgreSQL, the database could enforce tenant scope itself through row-level security. WMS §14 requires tenant scope to be enforced "in API, database, …", and FEDRAMP §8 allows "database/schema or enforced row isolation".
- **Rollingstone uses:** MySQL 8.4 LTS (DEV-01), which has **no row-level security**. Inside a shared schema, tenant isolation is therefore enforced in the **application layer**, not by the database engine.
- **Required controls:** all of the following are mandatory.
  1. **Hibernate tenant filter.** Every tenant-owned entity has a tenant column. The shared `rollingstone` tenant starter enables a Hibernate tenant filter for every session and transaction. The filter takes the tenant from the validated token (DEV-03). Business code cannot disable it or override its value.
  2. **Resource-level checks.** Before any entity is returned or changed, its tenant is compared with the caller's token tenant (`@PreAuthorize`/`@PostAuthorize` or a domain check), as required by FEDRAMP §5 and §8. This check backs up the filter in the places the filter does not reach.
  3. **Paths the filter does not cover.** These include native SQL, JDBC, bulk updates and DDL-level operations, and they must carry an explicit tenant predicate. Each one needs reviewed justification, and static/architecture tests flag any that lack it.
  4. **Schema rules.** Every unique key and index on a tenant-owned table is tenant-aware (WMS §18). There are no cross-service foreign keys (WMS §18). Each service has its own MySQL user, with grants limited to its own schema.
  5. **Mandatory cross-tenant tests.**
     - Every repository and every API endpoint has a negative test showing that a principal of tenant A cannot read, list, change or delete tenant B's resources.
     - CI fails when an endpoint or repository has no such test.
     - Cross-tenant denial also runs continuously against deployed environments (FEDRAMP §8 "Higher risk", §19).
  6. **Downstream scoping.** Tenant scope also applies to caches, topics, object paths and logs (WMS §14 "Isolation"). Moving from RLS to the application layer does not relax this.
- **Residual risk:** one missing predicate on a path the filter does not cover can expose another tenant's data. Controls 2, 3 and 5 compensate for this.
  - Record the risk in the SSP narratives for AC-3, AC-4 and SC-4 as a customer-implemented control.
  - Where the tier calls for it, apply stronger physical isolation (WMS §14 tiers, FEDRAMP §8 "Higher risk"). That choice is still open under C10.

## DEV-03 Keycloak topology and multi-issuer token validation
**Type:** Decision · **Sections:** FEDRAMP §3 "Segregation", §4, §8 "Identity and routing"; WMS §14, §15 · **Resolves:** C10 (identity part only)

- **Spec says:**
  - FEDRAMP §3 calls for a dedicated Keycloak for the federal environment.
  - FEDRAMP §8 calls for "tenant-specific realms or equivalent" and for deriving the tenant from the validated security context, "not untrusted X-Tenant-ID".
- **Rollingstone uses:**
  - **A separate Keycloak deployment for the federal environment.** It has its own database, keys, admin plane, logs and backups, and shares nothing with commercial Keycloak.
  - **Realm-per-tenant**, with realms named `rollingstone-<tenant-key>`. Keycloak Organizations are not used for tenant separation.
  - **Spring Security multi-issuer validation.** Each service uses an `AuthenticationManagerResolver` (the multi-issuer JWT resolver) built from an **allowlist of trusted issuers**. The allowlist is maintained by the tenant registry (WMS §14 "Global control plane"). Tokens from unknown issuers are rejected before any discovery or JWKS fetch. Each issuer's decoder checks the signature, expiry and audience.
  - **The tenant comes only from the validated token.** It is the realm of the validated `iss`. Any tenant claim in the token must match that realm. Headers (`X-Tenant-ID`), path or query parameters, and request bodies never set or override the tenant.
- **Consequences:**
  - Tenant provisioning (WMS §14 "Provisioning") creates the realm and registers its issuer.
  - Realm count at the target number of tenants must be load-tested.
  - The realm that issues workload tokens is still open (G15).

## DEV-04 Machine-to-machine authentication
**Type:** Decision · **Sections:** FEDRAMP §4 "OAuth2", §12 "REST and services"; WMS §15 "Machine access" · **Resolves:** O2 (fixes the options)

- **Spec says:** client credentials with "mTLS or private_key_jwt" (FEDRAMP §4), and "mTLS for edge gateways" (WMS §15).
- **Rollingstone uses:**
  - All workloads use **OAuth2 client credentials with `private_key_jwt`** client authentication.
  - **Edge gateways** also use **mTLS**.
  - **No shared client secrets.** `client_secret_basic`, `client_secret_post` and `client_secret_jwt` are disabled.
  - Every workload has its own client, so there is no client sharing.
  - Signing keys are held in the secret manager or KMS under workload identity, are rotated, and are listed in the cryptographic inventory (FEDRAMP §7, §9).
  - Delegated calls use scoped token exchange (FEDRAMP §4). Scheduled jobs use their own workload identity (FEDRAMP §12).

## DEV-05 RF devices offline: local queue, DPoP on reconnect
**Type:** Decision · **Sections:** WMS §13 "Offline", "Security"; WMS §21 "WAN outage", "Reconnect"; FEDRAMP §4 "Account lifecycle" · **Resolves:** C4

- **Spec says:**
  - WMS §13 and §21 let devices continue previously delegated work offline, using a durable local queue and replay.
  - FEDRAMP §4 disables offline tokens and sets 5-minute access tokens.
- **Rollingstone uses:**
  - **Offline tokens stay disabled.** No refresh or offline token is issued or stored on a device for offline use.
  - During a WAN outage, devices continue **only previously delegated work**. Each transaction is **queued locally** in the durable, encrypted device queue, with a unique transaction ID and replay protection (WMS §13 "Offline").
  - **On reconnect, the worker re-authenticates** with badge + PIN (DEV-06). The device then receives **sender-constrained (DPoP) tokens** bound to a key that the device holds.
  - The queue replays with stable IDs. The server re-evaluates authorization, validates versions, reconciles physical state and escalates conflicts (WMS §21 "Reconnect"). The server never trusts a client-side authorization decision made while offline.
  - The earlier proposal of server-signed task leases and device-signed transactions is not adopted.
- **Follow-ups:** G16 (attribution and limits of queued work) and G3 (FIPS on Android and edge).

## DEV-06 Session limits and RF badge + PIN re-authentication
**Type:** Decision · **Sections:** FEDRAMP §4 "Session baseline", "Account baseline"; WMS §13 · **Resolves:** C3

- **Spec says:** FEDRAMP §4 proposes access tokens of 5 minutes, SSO idle of 15 minutes, a maximum of 8 hours, and admin idle of 10–15 minutes. WMS §13 requires glove-friendly, minimal-typing RF use with a per-user session.
- **Rollingstone uses:**
  - The FEDRAMP §4 baseline **unchanged, for every client type, including RF**: **5-minute access tokens, 15-minute SSO idle, 8-hour maximum**. Admin idle stays at 10–15 minutes, and refresh tokens rotate with restricted reuse.
  - **RF devices re-authenticate quickly with badge + PIN.** When the idle or maximum limit is reached, the worker scans their badge and enters a PIN. This starts a new session, so the worker does not type full credentials.
  - Shifts longer than 8 hours therefore re-authenticate at the 8-hour limit. No agency-parameter deviation is requested.
- **Conditions:**
  - The PIN is a credential. It is stored with PBKDF2 (FEDRAMP §4 "Passwords"), and the FEDRAMP §4 lockout of 3 failures in 15 minutes applies.
  - Badge + PIN is implemented as a Keycloak authenticator, which falls under the FEDRAMP §13 scanning scope for Keycloak SPIs.
  - Each re-authentication is audited with its auth method (FEDRAMP §10).
- **MFA constraint:**
  - **Badge + PIN counts as multi-factor authentication only if the badge is a cryptographic authenticator**: a **PIV/PIV-I smart card** or a **FIDO2 card**. In that case the badge is something the worker has, proven by a private-key operation, and the PIN is something the worker knows.
  - **Barcode badges and plain RFID badges** (static identifiers that can be copied) are **not** an authenticator factor. With either, badge + PIN is **single-factor**, and the audit record's auth method must say so.
  - With a non-cryptographic badge, RF fast re-authentication does not satisfy IA-2 MFA for floor workers.
  - Whether a cryptographic badge + PIN, with or without the device certificate, satisfies IA-2 for non-privileged floor workers still **needs assessor confirmation**. C5 stays open, and G17 tracks the authenticator design.

## DEV-07 Full-scope federal boundary; separate commercial deployment
**Type:** Deviation (WMS §01 scope, WMS §14 Figure 14-1 topology) + Decision (FEDRAMP §3) · **Sections:** WMS §01, §14, §21; FEDRAMP §2, §3, §12, §15 · **Resolves:** C6, C9

- **Spec says:**
  - WMS §01 treats OMS and TMS as external systems.
  - WMS §14 has one global control plane (tenant registry, identity configuration, billing) routing to US, Europe and Asia cells.
  - FEDRAMP §2 and §11 cover orders, transportation and finance.
  - FEDRAMP §3 recommends a separate federal environment.

### Inside the FedRAMP authorization boundary
The boundary contains **the complete Rollingstone SaaS**:
- **Business services:** wave planning, execution, inventory/reservation, inbound/receiving, outbound/shipping, order management, transportation, finance/billing, master data.
- **Monitoring:** all three concerns in DEV-08.
- **Identity and audit:** the federal Keycloak deployment (DEV-03) and the audit pipeline.
- **AI:** the Python Flask agentic chatbots and AI employees.

Every deployable is listed in `docs/specs/SERVICE_MAP.md`. That list is the basis of the CM-8 component inventory (FEDRAMP §3).

### Federal environment
- **Region:** US authorized region(s) only. The failover/recovery region lies inside the same authorization (WMS §14 "Failover", §21 "Regional outage"; FEDRAMP §15).
- **Dedicated resources** (FEDRAMP §3 "Segregation"):
  - cloud accounts/projects, clusters, Keycloak (DEV-03)
  - MySQL, Kafka, Redis, Temporal, object storage
  - KMS keys, logs, backups
  - CI/CD pipeline and artifact registries
- **Control plane:** its own tenant registry, billing and control plane. This replaces the single global control plane of WMS §14.
- **Tenants:** federal tenants run only here. This environment provides the WMS §14 "Regulated tier" guarantees.

### Commercial deployment
- **Regions:** US, Europe and Asia.
- **Code and pipeline:** built from the **same codebase**, but deployed through its own pipeline.
- **No sharing with the federal environment:** no shared infrastructure, identity (Keycloak, realms, clients), data stores, keys, logs, backups or registries.
- **No cross-references:** no configuration in either environment references the other.
- **Tenants:** commercial tenants never run in the federal environment, and data is never replicated between the two.

### External connections
External connections are limited to two kinds:
1. **Customer/agency systems:** ERP, customer OMS/TMS, agency identity providers, and suppliers/trading partners connected **on the customer's behalf**.
2. **Carriers.**

Rules for every connection:
- It is documented as a **CA-3 interconnection**, covering the parties, data, direction, protocol, authentication and owner.
- It enters through the **hardened API gateway** (`rollingstone-api-gateway`) behind the FEDRAMP §2 "Perimeter": DDoS protection, WAF, TLS and rate limiting.
- Machine authentication follows DEV-04. Partner protocols follow FEDRAMP §12 "Partners".

Further rules:
- **No third-party VANs.** EDI (850/856/861) is translated inside the boundary by `rollingstone-integration-service`.
- **Leveraged FedRAMP-authorized services**, such as CSP infrastructure, KMS, and where chosen a SIEM or model provider, are recorded in the SSP as leveraged/inherited services, not as interconnections.
- **No other outbound third-party calls**, including email/SMS providers, external LLM APIs, analytics SaaS and public webhooks to non-customers. Such a dependency needs either a leveraged authorized service or an amendment to this entry. This constrains G2.

### Still open
- **G3:** where the boundary line falls at warehouse edge and OT sites (edge gateways, RF devices, PLCs).
- **G20 (resolved by DEV-10):** SFTP and agency identity federation are not HTTP API-gateway traffic. DEV-10 decides their ingress path.

## DEV-08 Service map, data ownership and the three monitoring concerns
**Type:** Decision · **Sections:** WMS §02, §03, §18, §21, §23; FEDRAMP §10, §16, §19 · **Resolves:** G4, G5

- **Spec says:**
  - WMS §03 names six domain groups, and WMS §02 says the boundaries are logical.
  - The platform names three services (wave planning, execution, monitoring). That leaves inventory, inbound, master data and tenant management without an owner (G5), and "monitoring" undefined (G4).
- **Rollingstone uses:**
  - **`docs/specs/SERVICE_MAP.md`** is authoritative. Each bounded context has exactly one owning service with its own schema, MySQL user and Keycloak client, and only the owner writes its data.
  - **Single writers:**
    - `rollingstone-inventory-service`: balances, ledger and reservations.
    - `rollingstone-wave-planning-service`: the whole Wave state model and the release saga.
    - `rollingstone-execution-service`: Tasks.
    - `rollingstone-order-service`: Orders.
  - **"Wave planning"** is `rollingstone-wave-planning-service`, which covers WMS §07 "Waveless execution", §08 and §09. **"Execution"** is `rollingstone-execution-service`, which covers WMS §10, §09 19–24 and §13 server-side validation.
  - **"Monitoring" is three separate concerns:**
    1. **Business control tower:** `rollingstone-control-tower-service` (WMS §23).
    2. **Technical observability:** a platform stack fed by `rollingstone-observability-starter` (WMS §20, §21).
    3. **Security operations:** `rollingstone-audit-service`, `rollingstone-compliance-service` and the SIEM/SOC (FEDRAMP §10, §16, §19).
- **Conditions:**
  - Contexts marked **"Spec (thin)"** or **"Proposed — not in spec"** in the map have a reserved service boundary only. Their behavior is not built until a spec section is approved (G19). The same rule already applies to AI employees (G1).
  - New contexts, or changes of ownership, need an edit to SERVICE_MAP.md and an entry in its revision log.

## DEV-09 No Quarkus: all adapters are Spring Boot services
**Type:** Deviation · **Sections:** WMS §20 "Services" (amended by WMS revision R3); FEDRAMP §5, §14 · **Resolves:** C7

- **Spec said:** WMS §20 listed "Quarkus for selected adapters".
- **Rollingstone uses:**
  - **No Quarkus in Rollingstone code.**
  - Every adapter is a Spring Boot 4.1 service (DEV-01) that uses the shared `rollingstone-*-starter` security, tenant, audit and crypto controls. This covers equipment and protocol adapters, `rollingstone-edge-service` and integration connectors.
- **Rationale:**
  - **One set of controls.** FEDRAMP §5 requires one mandatory, reusable Spring security starter. Quarkus code would need a second implementation of the same controls, with separate assessment evidence (FEDRAMP §19, §21).
  - **One patch stream.** There is a single framework, SBOM and patch stream to keep current (FEDRAMP §14).
  - **One FIPS validation.** The Java crypto provider is validated once (DEV-01, G18).
  - **No bypass.** The Spring-specific controls stay in force: DEV-02 (Hibernate tenant filter) and DEV-03 (multi-issuer resolver).
- **Conditions:**
  - For edge footprint or startup time, tune Spring Boot (JVM, virtual threads, AOT) first.
  - Use a **GraalVM native image** only after confirming that the BC-FIPS provider stays in its validated configuration inside a native image (**Verify**, recorded with G18).
  - Any other framework needs an ADR that shows control parity, plus an amendment to this entry.
  - **Not affected:** Keycloak is built on Quarkus, but it is a vendor component deployed in FIPS mode (FEDRAMP §7 "Keycloak"), not Rollingstone code.

## DEV-10 Separate hardened entry points for SFTP and agency SSO
**Type:** Decision · **Sections:** FEDRAMP §2 "Perimeter", §4 "Federation", "Administration", §12 "Partners"; DEV-07 · **Resolves:** G20

- **Issue:** DEV-07 routes every external connection through `rollingstone-api-gateway`. That does not fit two cases: SFTP is not HTTP, and agency single sign-on (OIDC/SAML federation) terminates at the federal Keycloak, not at the API gateway.
- **Rollingstone uses:** three ingress paths, all behind the **same perimeter** (DDoS protection, load balancer, TLS, rate limiting; FEDRAMP §2 "Perimeter").
  1. **API gateway** (`rollingstone-api-gateway`): all REST, webhook and AS2 (HTTP) traffic, as in DEV-07.
  2. **SFTP entry point:** a dedicated, hardened SFTP endpoint, operated as part of `rollingstone-integration-service`. Its rules:
     - key-based authentication only, with one key per partner connection and no passwords
     - the server host key is published for host verification (FEDRAMP §12 "Partners")
     - FIPS-approved algorithms only (FEDRAMP §7)
     - one isolated, tenant-scoped directory per connection
     - received files are validated and scanned before processing
     - nothing else is exposed on this endpoint
  3. **Agency SSO entry point:** only the **public federation endpoints** of the federal Keycloak (DEV-03), behind the perimeter with WAF rules. Its rules:
     - the Keycloak admin console and Admin API stay on the private admin plane and are never exposed here (FEDRAMP §4 "Administration")
     - each agency IdP federation is configured in that agency's tenant realm only
- **Conditions:**
  - **Every** SFTP partner connection and **every** agency IdP federation has its own **CA-3 interconnection record**, covering parties, data, direction, protocol, authentication, owner and review date.
  - Both entry points log to the central audit pipeline (FEDRAMP §10), and appear in the boundary diagram and the CM-8 inventory (G12).
  - No other ingress path is allowed.

## DEV-11 AI model provider: Anthropic Claude on Amazon Bedrock in AWS GovCloud (US)
**Type:** Decision · **Sections:** FEDRAMP §18 "Models and data", "Agent identity", "Execution"; WMS §23 "AI assistant"; DEV-07 · **Resolves:** G2 (provider choice only)

- **Spec says:**
  - FEDRAMP §18 requires assessing the "provider authorization scope and contracts".
  - DEV-07 allows a model provider only inside the boundary, or as a leveraged FedRAMP-authorized service.
- **Rollingstone uses:** the Python Flask agentic chatbots (`rollingstone_chatbot`) and the AI employees (`rollingstone-ai-workforce-service` and their agent runtimes) in the federal environment use **Anthropic Claude models through Amazon Bedrock in the AWS GovCloud (US) regions**. No other model provider or endpoint is used in the federal environment.
- **How it is treated:**
  - Bedrock in AWS GovCloud (US) is a **leveraged service** under the cloud provider's FedRAMP authorization. It is recorded in the SSP as leveraged/inherited, not as a CA-3 interconnection (DEV-07).
  - The authorization scope and impact level of Bedrock, **and the availability of each intended Claude model in the GovCloud (US) regions**, must be confirmed before use (**Verify**). Models can reach GovCloud later than commercial regions, so pin the model IDs to what Bedrock lists in the GovCloud region.
- **Conditions:**
  - **Access path:**
    - Calls go over a private path only, with no public internet route: VPC interface endpoints when the federal environment runs in AWS GovCloud (US).
    - If the federal environment is placed on another cloud, the cross-cloud path needs its own decision first. Cloud selection is still open (C6 follow-up, O12).
    - Use the FIPS endpoints where AWS offers them for Bedrock in GovCloud (**Verify**, FEDRAMP §7).
  - **Identity:**
    - AWS workload identity only, with **no static AWS access keys**. The no-secrets-in-code rule applies.
    - Each chatbot and each AI employee workload has its own IAM role, allowed to invoke only the approved Claude model ARNs. This sits alongside its own Keycloak client for Rollingstone APIs (FEDRAMP §18 "Agent identity").
  - **Agent loop:** the agent loop and all tools run **inside the boundary**, in Rollingstone code. Anthropic's hosted Managed Agents service is not available on Bedrock and must not be used. Tools call Rollingstone APIs with scoped tokens, and high-risk actions need human approval (FEDRAMP §18 "Execution").
  - **Data:**
    - Prompts and responses stay in the federal environment's AWS account(s).
    - If Bedrock model invocation logging is enabled, it writes only to the federal environment's protected log store, with approved retention (G13).
    - Prompt and response content is classified and minimized before sending (G2).
  - **Audit:** every model call records model ID, tool, action, tenant and correlation ID (FEDRAMP §10, §18).
  - **Commercial deployment:** it does **not** use the federal AWS account or its Bedrock access (DEV-07). Its model provider is not set by this entry.
- **Still open under G2:** prompt/data classification, tenant isolation of conversation memory and retrieval, retention, prompt-injection defenses, the tool catalog and per-tool scopes, and the evaluation plan.

---

## Revision log

| Date | Change |
|---|---|
| 2026-12-09 | Created. Added DEV-01 to DEV-06. Both "Verify" facts are confirmed: MySQL 8.0 end of life in April 2026, and Spring Boot 3.5 OSS support ended on June 30, 2026. |
| 2026-12-09 | DEV-01: Java 25 made conditional on BC-FIPS CMVP certificate #4743; fallback is the newest Java LTS listed on the certificate (G18 open). DEV-06: added the MFA constraint (only PIV/PIV-I or FIDO2 badges count as a factor; C5 open). The WMS spec text in §02 and §20 now shows the DEV-01 versions (WMS revision note R2). |
| 2026-12-09 | Added DEV-07 (full-scope federal boundary; separate commercial US/Europe/Asia deployment; suppliers connect on the customer's behalf; no VANs) and DEV-08 (service map in `SERVICE_MAP.md`; three monitoring concerns). |
| 2026-12-09 | Added DEV-09 (no Quarkus; WMS §20 amended by revision R3), DEV-10 (separate hardened SFTP and agency SSO entry points behind the same perimeter, each with its own CA-3 record) and DEV-11 (Anthropic Claude on Amazon Bedrock in AWS GovCloud (US) as the federal AI model provider). |

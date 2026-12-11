# ADR-0006: Authorization policy model: in-service evaluation from owned scope projections

> **Status:** Accepted · **Date:** 2026-12-10 · **Product:** Rollingstone
> **Implements:** WMS §15 "Scope model", "Policy checks", "Separation of duties", "Audit"; WMS §16 (revision R6);
> WMS §20 "Security" ("OPA or equivalent"); FEDRAMP §5, §11 "Policy dimensions", "Orders and suppliers", §18 "Execution";
> DEV-02, DEV-03; ADR-0002; docs/analysis/spec-gap-analysis.md G8, G9
> **Affects:** the new `rollingstone-policy-starter`; `rollingstone-access-service` (owner of scope assignments);
> every service that checks facility, zone or owner scope; `rollingstone-masterdata-service` (dual approval)

## Context
- **WMS §15** sets the policy requirements:
  - authorization by tenant, facility, owner, zone and operation, derived from verified identity and authoritative
    assignments;
  - policy checks that combine role, facility membership and context;
  - separation of duties;
  - an audit record carrying the policy version.
- **FEDRAMP §11** adds organization and business unit, and asks for dual approval of sensitive master data.
- **WMS §20** names "OPA or equivalent" as the policy layer. **G8** asks for the merged dimensions and the engine
  choice to be decided in an ADR.
- **Phase 2 checks only two things:** the tenant, taken from the validated issuer (DEV-03), and coarse OAuth scopes
  with `@PreAuthorize`. A supervisor with `inventory.read` can read every warehouse of the tenant.
- **Data ownership:** CLAUDE.md requires that services read other contexts only through events or projections they
  own, never through another service's schema.

## Decision

### 1. Engine: an in-process evaluator in a shared starter
- **The evaluator is a Java library,** `rollingstone-policy-starter`, running in-process in each service. It is
  plain Java, so it runs on the service's BC-FIPS JVM with no other crypto module and no network hop.
- **Interface:** `RollingstonePolicy.decide(PolicyRequest) → PolicyDecision(allowed, reason, policyVersion)`.
  - `PolicyRequest` holds: subject, actor type, tenant, roles, resource type, resource attributes, action and context.
  - Spring Security calls it through a `@policy` bean, used in `@PreAuthorize`. Repositories call it through query
    predicates for lists.
- **OPA is not used now.** Each service would need an OPA sidecar or daemon:
  - one more component per service, whose Go crypto would need its own FIPS-validated build (FEDRAMP §7);
  - a network hop on every request;
  - Rego policies outside the Java test kit that proves cross-tenant isolation.

  The interface keeps OPA possible later, through an amendment to this ADR.

### 2. Dimensions (G8)
| Dimension | Source | Phase |
|---|---|---|
| Tenant | the validated issuer's realm (DEV-03), never request data | Phase 2, unchanged |
| Role | realm roles in the validated token | 3a |
| Facility, zone, owner | the scope assignments owned by `rollingstone-access-service`, through the service's own projection (section 3) | 3a |
| Resource, action | the endpoint and the resource's attributes (its warehouse, zone, owner) | 3a |
| Organization, business unit (FEDRAMP §11) | reserved fields in the scope record; evaluated once a spec defines the tenant's organization structure | later (G8 stays open for these two) |
| Context: shift, certification, device trust, thresholds (WMS §15) | execution and equipment services | Phase 7 |

### 3. Where scopes come from
- **Authoritative scope assignments** live in `rollingstone-access-service` (MAP row 2), which publishes
  `UserScopeChanged` and `UserDisabled` (WMS §17 revision R6).
  - Each event carries the full current state, keyed by tenant and user.
- **Each checking service keeps its own `user_scope_projection`** in its own schema, fed by those events through the
  messaging starter. The projection ignores out-of-order older versions.
  - No service calls the access service while authorizing a request.
  - An access-service outage never blocks a decision, and never widens one either.
- **Freshness:** a scope removal or a user disable takes effect in each service within the measured event lag
  (Phase 3a AC6). A disabled user is denied at once on the next request, even with an access token that is still valid.

### 4. Rules
- **Deny by default.**
  - A user with no scope record is denied, whatever roles they hold.
  - Roles never imply a facility, zone or owner scope.
- **Tenant-wide access is an explicit grant,** `ALL` on the facility dimension. A network director gets tenant-wide
  read through such a grant (WMS §16).
- **Out of scope looks like not found.**
  - A single resource outside the user's scope returns **404**, exactly as a cross-tenant resource does (ADR-0002),
    so its identifiers cannot be probed.
  - An in-scope resource whose action the user's role does not allow returns **403**.
- **Lists are filtered in SQL** by the user's scope, together with the tenant predicate (DEV-02). They are never
  filtered in memory after loading.
- **Workload tokens:** a service acting on behalf of a user is checked against that user's scope (same-realm token
  exchange, DEV-12). A service acting for itself is limited to its client's scopes and audience. Neither ever gets an
  implicit `ALL` grant.

### 5. Separation of duties and dual approval (FEDRAMP §11, §18; WMS §15)
- **The evaluator offers a maker-checker check:** the approver must hold the approver role, must not be the subject
  who proposed the change, and must not be an AI actor approving an AI proposal (FEDRAMP §18 "Execution").
- **Sensitive master data** (maintainer decision D3, 2026-12-10). These changes take effect only after a different
  person approves them:
  1. activating or deactivating a **supplier**, **carrier** or **inventory owner**;
  2. changing a business partner's **identifiers** (for example GLN, SCAC or EDI identifiers);
  3. changing an item's **lot or serial tracking requirements**;
  4. changing an item's **unit-of-measure conversions**.
- **Roles (WMS §16, revision R6; G9):**
  - `master-data-maintainer` proposes a change.
  - `master-data-approver` approves or rejects it, never their own.
  - Holding both roles does not lift the rule.
- **Other master-data changes** take effect at once, and are audited.

### 6. Policy version and audit
- **The policy version** is the version of the starter's rule set, a constant raised whenever a rule changes.
  - Every decision returns it.
  - The audit starter writes it into the FEDRAMP §10 "policy version" field.
- **What is audited:**
  - every write, with its decision;
  - every denial, including out-of-scope 404s;
  - each with the reason code.

  Token contents and scope lists are never logged.

## Consequences
- **Each checking service consumes the access context:**
  - its consumer queue;
  - an inbox and the scope projection in its schema;
  - a broker permission granted in `infra/rabbitmq/definitions.json.tmpl`, with a permissions test.
- **Authorization is eventually consistent for grants and revocations,** within the event lag. The lag is measured
  and tested. Disabled users are also refused by Keycloak, whose sessions are revoked (WMS §15 "Lifecycle").
- **Cross-scope negative tests join the cross-tenant tests** in every service: out-of-scope reads return 404 and lists
  exclude out-of-scope rows.
- **Alternatives rejected:**
  - **An OPA sidecar** (section 1).
  - **Keycloak Authorization Services:** it couples every decision to a remote call into the identity provider, and
    puts business scope data into Keycloak, against DEV-12's automation-only rule for realm configuration.
  - **Facility scopes as token claims:** tokens would grow with every warehouse, revocation would wait for token
    expiry, and Keycloak would hold business assignments.
- **Production:** unchanged. A move to OPA, or to an external policy decision point, needs an amendment to this ADR
  with a FIPS-validated build.

## Revision log

| Date | Change |
|---|---|
| 2026-12-10 | Accepted (Phase 3a decisions D2 and D3). |
| 2026-12-11 | Section 4 clarified for resources that belong to no facility (Phase 3a section 6, master data): reading them is covered by any grant, narrowed by the grant's owner; changing them needs an `ALL` grant, narrowed by its owner, and a resource shared by every owner needs `ALL` with no owner. Policy version `rollingstone-policy-3`. Section 5 unchanged. |

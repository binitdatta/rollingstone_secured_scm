# Rollingstone roadmap: phases to a complete local POC

> **Product:** Rollingstone · **Status:** Proposed, awaiting approval · **Date:** 2026-12-10
> **Implements:** WMS §24 "Implementation roadmap"; FEDRAMP §22; MAP §4 "Build order" (DEV-08); ADR-0001
> **Inputs:** `docs/specs/*.md`, `docs/analysis/spec-gap-analysis.md`, `docs/plan/PHASE-2-FOUNDATION.md`

## Principles
- **Vertical slices.** Each phase delivers business capabilities end to end: services, events, the screens people
  use and the security controls (WMS §24: "Deliver vertically integrated business capabilities in phases").
  - The Angular portal starts in Phase 3a.
  - The Android RF app starts with execution (Phase 7).
- **Order.** Phases follow MAP §4 (WMS §24 rows, alongside FEDRAMP §22 Q1–Q2).
- **Local POC first** (decided 2026-12-10). The goal is a complete local POC: every in-spec service, the portal and
  the FedRAMP controls, running on the developer's own MySQL, Keycloak, RabbitMQ (DEV-13) and Temporal.
  - GitHub Actions, branch rules and cloud deployment (GCP, which needs an ADR first) come afterwards.
  - Phase 2 AC12, a green pipeline, is deferred, not dropped.
- **Gates for every phase:**
  1. A phase plan in `docs/plan/` is approved before any code is written.
  2. Sections are built with tests. Each commit cites the sections it implements.
  3. Unit tests, integration tests (Testcontainers), cross-tenant tests, gitleaks and the citation check pass locally.
  4. The maintainer's runbook checkpoint: build, run and use it.
- **Thin and proposed contexts** (MAP "Spec (thin)" and "Proposed — not in spec") get an approved spec section
  before any of their behavior is built (G19).
- **Per new service:**
  - its own schema `rollingstone_<context>`
  - a DML-only runtime user and a migration user
  - Keycloak clients generated from the realm template
  - a port pair from the README "Local ports" table
  - a run configuration in `.run/`

## Phases

| Phase | Capability (WMS §24 row) | Services (MAP row) | UI | Local infrastructure added |
|---|---|---|---|---|
| **2 ✓** | Foundation and the inventory reservation slice | starters, CI, inventory (8) | none (API only) | MySQL, Keycloak, RabbitMQ |
| **3a** | SaaS foundation; facility and inventory model (01–02) | tenant (1), access (2), facility (3), master data (4); platform realm; messaging starter; G8 policy enforcement | **Portal shell:** sign-in, role- and scope-aware navigation, facilities and locations, items and partners, inventory availability, user scopes | RabbitMQ (already running), Node/Angular |
| **3b** | Security operations foundation (FEDRAMP §22 Q1–Q2) | audit (24), compliance (25), API gateway (22); decide C10; Keycloak admin-event drift detection (DEV-12) | Audit search for auditors; portal through the gateway | — |
| **4** | Inbound execution (03) | inbound (6), device (5), yard (7; spec first, G19) | Receiving, putaway, dock appointments | — |
| **5** | Inventory control and replenishment (04) | inventory control (10), replenishment (9) | Counts, adjustments with independent approval, holds, replenishment | — |
| **6** | Outbound orders; wave planning and allocation (05–06) | order (11), wave planning (12) with the Temporal release saga | Orders; wave planning, approval and release | Temporal |
| **7** | Picking and packing (07) | execution (13), shipping (15, pack); labor (18; spec first) | **Android RF app** (badge + PIN, DPoP, offline queue); pick and pack | — |
| **8** | Shipping and TMS (08) | shipping (15), transportation (16), returns (17), integration and EDI (21) | Ship, load, carriers, returns | — |
| **9** | MHE/edge integration and simulators (09) | equipment (19), edge (20); G3 decided first | Equipment status | — |
| **10** | Control tower, optimization, SaaS maturity (10–12) | optimization (14; slotting spec first), control tower (23), billing (26) | Control tower dashboards, billing | Redis if needed |
| **11** | After their specs are approved (G1, G2, G19) | 3PL billing (27), VAS (28), chatbots (29), AI workforce (30) | Chatbot, AI workforce administration | — |
| **Later** | Pipeline and deployment | Green CI (Phase 2 AC12), ruleset on `main`, GCP deployment ADR and manifests | — | — |

## Revision log

| Date | Change |
|---|---|
| 2026-12-10 | Created. Proposed for approval. |
| 2026-12-10 | DEV-13: RabbitMQ replaces Kafka; a Kafka use case may be added after the POC is complete. |

# Rollingstone

> **Rollingstone is a demonstration of FedRAMP-grade SaaS engineering. It is not FedRAMP authorized,
> it is not an ATO submission, and nothing in this repository is an SSP, an authorization package or
> authorization evidence.** It processes **synthetic data only** (ADR-0001).

Rollingstone is a multi-tenant supply-chain SaaS platform centred on warehouse management. This repository
holds the Phase 2 engineering foundation (`docs/plan/PHASE-2-FOUNDATION.md`): the monorepo, the shared
Spring Boot starters, the Keycloak realm design, the local stack, the CI pipeline and the first vertical
slice (inventory reservations).

*Implements: docs/plan/PHASE-2-FOUNDATION.md §1; ADR-0001 §1 and "Consequences" (presentation).*

## Layout

```
pom.xml                         rollingstone-build: Maven aggregator
platform/rollingstone-bom       third-party version pins (Spring Boot 4.1.x, BC-FIPS 2.0.0, ...)
platform/rollingstone-parent    build rules: Java 21, Enforcer bans, SBOM, SpotBugs, Jib
starters/                       shared security, tenant, audit starters and the cross-tenant test kit
services/                       Spring Boot services (one owning service per bounded context, DEV-08)
agents/                         Python uv workspace for chatbots and AI employees (reserved in Phase 2)
infra/local                     Docker Compose local stack and bootstrap script
infra/keycloak                  realm template and renderer
security/                       approved scan exceptions and scanner configuration
scripts/                        repository checks used by CI
docs/                           specs (source of truth), ADRs, gap analysis, plans
```

## Prerequisites

- JDK 21 (DEV-01). The Maven Wrapper (`./mvnw`) pins Maven 3.9.16 with a checksum.
- Docker with Compose v2 (local stack and Testcontainers).
- [uv](https://docs.astral.sh/uv/) for the Python workspace.

## Build and test

```bash
./mvnw verify                     # compile, unit tests, ArchUnit, Testcontainers integration tests
scripts/test-enforcer-rules.sh    # proves the Maven Enforcer bans (Quarkus, bcrypt, non-FIPS BC, other Boot lines)
(cd agents && uv sync --frozen && uv run ruff check . && uv run bandit -q -c pyproject.toml -r packages apps && uv run pytest)
```

## Source of truth

The authoritative specifications are `docs/specs/*.md`. Rollingstone deviations and binding decisions are
in `docs/specs/DEVIATIONS.md` (DEV-NN), the service map in `docs/specs/SERVICE_MAP.md`, and the POC scope
in `docs/adr/ADR-0001-poc-scope.md`. Every change cites the sections it implements.

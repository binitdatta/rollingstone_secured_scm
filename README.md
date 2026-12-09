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

## Local stack

MySQL 8.4 and Keycloak 26 with the `rollingstone-tenant-a` and `rollingstone-tenant-b` realms (ADR-0001 §6).
Images are pinned by digest in `infra/images.env`, and the tests use the same pins.

```bash
infra/local/bootstrap.sh                                   # once: generates local passwords, workload keys, realms
docker compose -f infra/local/compose.yaml up -d --wait    # MySQL on 127.0.0.1:3307, Keycloak on 127.0.0.1:8180
docker compose -f infra/local/compose.yaml down -v         # stop and delete the local data
```

Everything `bootstrap.sh` generates is git-ignored:
- `infra/local/.env` and `infra/local/.generated/` hold the image pins, database passwords and the RSA keys for
  `private_key_jwt`.
- `infra/local/.env.local` holds the service runtime settings.
- `infra/keycloak/.generated/` holds the rendered realms and the synthetic test-user passwords.

Keycloak runs in non-FIPS dev mode over HTTP on localhost (ADR-0001; G21). *Production:* FIPS strict mode, TLS and
a separate federal deployment. MySQL requires TLS for every connection.

### Inventory service on the local stack

`rollingstone-inventory-service` (MAP row 8) runs against the stack with the `local` profile. Flyway migrates as
`rs_inventory_migrator`; the service itself connects as the DML-only `rs_inventory_app`.

```bash
./mvnw -B -ntp install -DskipTests
cd services/rollingstone-inventory-service/target
java -Djarmode=tools -jar rollingstone-inventory-service-0.1.0-SNAPSHOT.jar extract --destination extracted
set -a; . ../../../infra/local/.env.local; set +a
SPRING_PROFILES_ACTIVE=local java -jar extracted/rollingstone-inventory-service-0.1.0-SNAPSHOT.jar
# API on :8080, actuator on :8081
```

Run the **extracted** layout, not the fat jar: BC-FIPS checks its own module checksum at startup and cannot do so
from inside a nested jar, so the fat jar exits with `Module checksum failed`. The Jib image already holds every
dependency as a plain jar.

Get a workload token with `private_key_jwt` using a key from `infra/local/.generated/keys/<tenant>/` (see
`KeycloakTokens.clientAssertion` in `rollingstone-tenant-test`). Kafka is not part of the local stack, so the event
and audit relays are off and events stay in their outboxes. *Production:* relays on, Kafka over TLS (ADR-0003).

## CI

`.github/workflows/ci.yml` runs these jobs on every pull request and every push to `main`:
- **validate:** gitleaks, the `Implements:` citation check, the security exceptions register, actionlint and the
  Maven Enforcer.
- **build:** unit tests, ArchUnit, and Ruff, Bandit and pytest for the Python workspace.
- **integration:** the Testcontainers suites and the log scan.
- **sast:** Semgrep and SpotBugs with FindSecBugs.
- **sca-sbom:** CycloneDX SBOMs, Grype, OWASP Dependency-Check and pip-audit.
- **package** (`main` only): a Jib image scanned by Trivy, pushed to GHCR, signed with keyless Cosign, and given SBOM
  and provenance attestations.

Every action is pinned to a commit SHA (ADR-0001 §5; FEDRAMP §13).

## Source of truth

The authoritative specifications are `docs/specs/*.md`. Rollingstone deviations and binding decisions are
in `docs/specs/DEVIATIONS.md` (DEV-NN), the service map in `docs/specs/SERVICE_MAP.md`, and the POC scope
in `docs/adr/ADR-0001-poc-scope.md`. Every change cites the sections it implements.

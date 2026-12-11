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
starters/                       shared security, tenant, audit, messaging starters and the cross-tenant test kit
services/                       Spring Boot services (one owning service per bounded context, DEV-08)
agents/                         Python uv workspace for chatbots and AI employees (reserved in Phase 2)
infra/local                     Docker Compose local stack, bootstrap, native setup (native/), API scripts (api/)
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

### Local ports

Every service has its own fixed pair of ports, so services, Keycloak and MySQL can all run at once. Port 8080 is
never used by a Rollingstone service: it is left for a developer's own Keycloak.

| What | Port |
|---|---|
| Your own MySQL / Keycloak (native setup) | 3306 / 8080 |
| Compose MySQL / Keycloak | 3307 / 8180 |
| Your own RabbitMQ AMQP / console (native setup) | 5672 / 15672 |
| Compose RabbitMQ AMQP / console | 5673 / 15673 |
| `rollingstone-inventory-service` API / actuator | 8090 / 8091 |
| `rollingstone-tenant-service` API / actuator and `/actuator/jwks` | 8092 / 8093 |
| `rollingstone-access-service` API / actuator and `/actuator/jwks` | 8094 / 8095 |
| `rollingstone-facility-service` API / actuator | 8096 / 8097 |
| `rollingstone-masterdata-service` API / actuator | 8098 / 8099 |
| Platform operator sign-in (`tenant-api.sh`, loopback redirect) | 127.0.0.1:4299 |

### Inventory service on the local stack

`rollingstone-inventory-service` (MAP row 8) runs against the stack with the `local` profile. Flyway migrates as
`rs_inventory_migrator`; the service itself connects as the DML-only `rs_inventory_app`.

```bash
./mvnw -B -ntp install -DskipTests
set -a; . infra/local/.env.local; set +a
SPRING_PROFILES_ACTIVE=local java -jar services/rollingstone-inventory-service/target/rollingstone-inventory-service-0.1.0-SNAPSHOT.jar
# API on :8090, actuator on :8091
```

The jar needs the `target/fips-lib/` folder next to it. BC-FIPS checks a checksum of its own jar at startup and must
stay a separate, unmodified jar file, so the build keeps it out of the fat jar, copies it to `fips-lib/` and references
it from the jar manifest (`rollingstone-service` profile in `rollingstone-parent`). Copy both together if you move
the jar. The Jib image holds every dependency as a plain jar and is unaffected.

The `local` profile must be given explicitly. A service started without a profile refuses to start, so a production
deployment can never fall back to local settings such as localhost Keycloak issuers.

Get a workload token with `private_key_jwt` using a key from `infra/local/.generated/keys/<tenant>/` (see
`KeycloakTokens.clientAssertion` in `rollingstone-tenant-test`). RabbitMQ is part of both local stacks, so the event
and audit relays run as in production: inventory events go to the `rollingstone.inventory.events` exchange, audit
events to `rollingstone.audit` in the separate `rollingstone-audit` vhost, both confirmed by the broker. Watch them in
the RabbitMQ console (Compose: http://localhost:15673, user `rollingstone-broker-admin`, password in
`infra/local/.generated/rabbitmq.env`). Topology and permissions: `infra/rabbitmq/` (ADR-0005; DEV-13).
*Production:* TLS only, FIPS-validated crypto, credentials from the secret manager.

### Using your own MySQL, Keycloak and RabbitMQ (no Docker)

If you already run MySQL 8, a standalone Keycloak 26 and RabbitMQ 4 on your machine, `infra/local/native/setup.sh`
provisions them from the same templates, keys and generated passwords as the Compose stack. Run it in your own
terminal: it asks for the MySQL and Keycloak admin passwords and never stores them. RabbitMQ is configured with
`rabbitmqctl`, which needs no password. Integration tests still use Testcontainers (Docker).

```bash
export KEYCLOAK_HOME=/path/to/keycloak-26.x            # the directory containing bin/kcadm.sh
export ROLLINGSTONE_REALM_RSA_KEY_SIZE=4096            # only for Keycloak 26.2.x (see below)
infra/local/native/setup.sh                            # prepare, mysql, platform, rabbitmq, env
# Defaults: MySQL 127.0.0.1:3306 as root, Keycloak http://localhost:8080 as admin; override with
# ROLLINGSTONE_MYSQL_PORT, ROLLINGSTONE_MYSQL_ADMIN, ROLLINGSTONE_KEYCLOAK_URL, ROLLINGSTONE_KEYCLOAK_ADMIN.
# RabbitMQ: localhost:5672 through rabbitmqctl; override with ROLLINGSTONE_RABBITMQ_PORT, ROLLINGSTONE_RABBITMQCTL.

# Tenants are provisioned by rollingstone-tenant-service, never imported (Phase 3a §2.2, §3.1).
SPRING_PROFILES_ACTIVE=local java -jar \
  services/rollingstone-tenant-service/target/rollingstone-tenant-service-0.1.0-SNAPSHOT.jar         # :8092, actuator :8093
infra/local/api/tenant-api.sh provision tenant-a "Synthetic Tenant A"   # signs you in as a platform operator
infra/local/api/tenant-api.sh provision tenant-b "Synthetic Tenant B"
infra/local/native/setup.sh keycloak                   # stand-in clients; personas controller, supervisor, picker, maintainer, approver (sign-ins checked)
infra/local/native/setup.sh check

SPRING_PROFILES_ACTIVE=local java -jar \
  services/rollingstone-inventory-service/target/rollingstone-inventory-service-0.1.0-SNAPSHOT.jar   # :8090, actuator :8091
# or: SPRING_PROFILES_ACTIVE=local ./mvnw -B -ntp -pl services/rollingstone-inventory-service spring-boot:run

infra/local/api/inventory-api.sh                       # token, then POST a receipt and GET availability

SPRING_PROFILES_ACTIVE=local java -jar \
  services/rollingstone-access-service/target/rollingstone-access-service-0.1.0-SNAPSHOT.jar         # :8094, actuator :8095
infra/local/api/access-api.sh tenant-a roles           # signs you in as tenant-a's administrator (passkey)
infra/local/api/access-api.sh tenant-a scopes picker.tenant-a WH1 WH2/Z1
infra/local/api/inventory-api.sh --sku SKU-1 --quantity 25 --tenant tenant-b

SPRING_PROFILES_ACTIVE=local java -jar \
  services/rollingstone-facility-service/target/rollingstone-facility-service-0.1.0-SNAPSHOT.jar     # :8096, actuator :8097
infra/local/api/facility-api.sh tenant-a create-warehouse WH1 "Synthetic DC 1" America/Chicago
infra/local/api/facility-api.sh tenant-a generate WH1 RSV "{zone}-{aisle}-{bay}-{level}" 1-20:2 1-50:3 A,B,C,D

SPRING_PROFILES_ACTIVE=local java -jar \
  services/rollingstone-masterdata-service/target/rollingstone-masterdata-service-0.1.0-SNAPSHOT.jar # :8098, actuator :8099
infra/local/api/masterdata-api.sh tenant-a maintainer.tenant-a create-partner SUP-1 SUPPLIER "Synthetic Supply"
infra/local/api/masterdata-api.sh tenant-a approver.tenant-a requests
infra/local/api/masterdata-api.sh tenant-a approver.tenant-a approve REQUEST_ID

TOKEN=$(infra/local/native/token.sh tenant-a rollingstone-wave-planning-service-client)
curl -H "Authorization: Bearer $TOKEN" "http://localhost:8090/v1/inventory/availability?warehouseId=WH-1&sku=SKU-1"
```

What it changes on your servers:
- **MySQL:** one schema per service (`rollingstone_inventory`, `rollingstone_tenant`, `rollingstone_access`,
  `rollingstone_facility`, `rollingstone_masterdata`), each with two TLS-only users: a DML-only runtime user (`rs_<service>_app`) and a DDL user
  for Flyway (`rs_<service>_migrator`).
- **Keycloak:**
  - the `rollingstone-platform` realm, with synthetic platform operators in
    `infra/keycloak/.generated/platform-users.env`. A passkey is registered at first sign-in;
  - in `master`, one client, `rollingstone-tenant-provisioner`. Its service account holds `create-realm` only
    (`setup.sh platform`; DEV-12). Keycloak makes it administrator of the realms it creates, and of no others;
  - the tenant realms, created by the tenant service when you provision them. The `keycloak` step then adds the
    stand-in workload clients for services that do not exist yet, from the rendered template.

  Nothing else in `master` is changed.

**Existing local setups.** Tenant realms imported by an earlier version of `setup.sh` are no longer trusted: every
service now trusts a tenant only after the tenant service activates it. Delete them with
`ROLLINGSTONE_REPLACE_REALMS=1 infra/local/native/setup.sh keycloak`, then provision them as above. Re-run the
`prepare`, `mysql` and `env` steps first: they add the tenant service's passwords, users and settings.

Keycloak 26.2.x rejects the template's RSA 3072 realm key (HTTP 500 on import). For such a release, set
`ROLLINGSTONE_REALM_RSA_KEY_SIZE=4096`. It is the only value allowed, so the key is never weaker than the template's.
It applies to the platform realm and, through the `env` step, to every realm the tenant service provisions.
To remove everything: drop each `rollingstone_<service>` schema and its `rs_<service>_app` and `rs_<service>_migrator`
users, delete the realms, and
delete the `rollingstone-tenant-provisioner` client from `master`.

The Compose stack does not yet create the provisioner client, so provisioning runs on the native stack until Phase 3a
section 9 (docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1).

### Running from IntelliJ IDEA (Community Edition is enough)

1. **Open** the repository root (`File > Open`, select the folder) and let IntelliJ import it as a Maven project.
2. **SDK:** `File > Project Structure > Project`: SDK = a JDK 21 (Temurin 21 recommended), language level 21.
3. **Build:** in the Maven tool window run `Rollingstone build > Lifecycle > install` once (or
   `./mvnw -B -ntp install -DskipTests` in a terminal), so the starters are installed for the service module.
4. **Run:** start **Rollingstone tenant service (local)** first, then **Rollingstone inventory service (local)**
   (shared run configurations in `.run/`). Each reads its own file in `infra/local/.generated/`.
   Both start from the repository root with the `local` profile. Their files are written by
   `infra/local/native/setup.sh env`. A service is ready only once it has read the tenant stream.
   Health: http://localhost:8091/actuator/health. API: http://localhost:8090/v1/inventory/...
5. **Call it:** `TOKEN=$(infra/local/native/token.sh tenant-a rollingstone-wave-planning-service-client)`, then curl as above.
6. **Tests:** unit tests run from the IDE as usual. The `*IT` classes need Docker running (Testcontainers starts
   MySQL 8.4, Keycloak 26.8.2 and RabbitMQ 4.4.1); run them with `./mvnw verify` or from the IDE.

The IDE runs with dependency jars from `~/.m2`, so BC-FIPS passes its self-check there too.

Version parity: the specs pin MySQL 8.4 LTS and Keycloak 26.x on the latest patch (DEV-01), and the tests run
MySQL 8.4 and Keycloak 26.8.2. Other 8.x or 26.x versions are fine for trying things out, but results are only
authoritative on the pinned versions.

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

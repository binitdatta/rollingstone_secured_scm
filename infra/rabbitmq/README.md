# Rollingstone RabbitMQ topology

*Implements: ADR-0005; DEV-13; WMS §17 "Reliability"; FEDRAMP §8 "Messaging", §10, §12 "Messaging"*

`definitions.json.tmpl` is the single source of truth for the broker's virtual hosts, exchanges, queues, bindings,
users and permissions. Services never declare topology: they hold no `configure` permission (ADR-0005).

| Consumer of the template | How it is applied |
|---|---|
| Docker Compose (`infra/local/compose.yaml`) | `bootstrap.sh` renders it to `infra/local/.generated/rabbitmq/definitions.json`; the broker loads it at boot (`rollingstone.conf`) |
| Testcontainers (`RollingstoneRabbitMq` in `rollingstone-tenant-test`) | rendered with generated test passwords and loaded at boot, from the same digest-pinned image |
| Your own RabbitMQ (`infra/local/native/setup.sh rabbitmq`) | rendered by `bootstrap.sh`, then imported with `rabbitmqctl import_definitions` |

`@@NAME@@` placeholders are filled with generated passwords into git-ignored files. Never put a literal password in the
template.

## What it defines

| Virtual host | Exchange (topic) | Bound to | Who may write | Who may read |
|---|---|---|---|---|
| `rollingstone` | `rollingstone.inventory.events` | stream `rollingstone.inventory.events.stream` (7 days, replay) | `rollingstone-inventory-service` | consumers, from Phase 3a |
| `rollingstone` | `rollingstone.tenant.events` (TenantActivated, TenantSuspended) | stream `rollingstone.tenant.events.stream` (no age limit: full-state reference data, ADR-0005 §3) | `rollingstone-tenant-service` | every service reads the stream itself, from its first offset: it is the trusted-issuer allowlist (Phase 3a §2.2) |
| `rollingstone` | `rollingstone.access.events` (UserScopeChanged, UserDisabled) | stream `rollingstone.access.events.stream` (no age limit: full-state reference data, ADR-0005 §3) | `rollingstone-access-service` | consumers, through their own queues |
| `rollingstone` | `rollingstone.facility.events` (WarehouseChanged, LocationChanged) | stream `rollingstone.facility.events.stream` (no age limit: full-state reference data, ADR-0005 §3) | `rollingstone-facility-service` | consumers, through their own queues |
| `rollingstone` | `rollingstone.masterdata.events` (ItemChanged, PartnerChanged) | stream `rollingstone.masterdata.events.stream` (no age limit: full-state reference data, ADR-0005 §3) | `rollingstone-masterdata-service` | consumers, through their own queues |
| `rollingstone-audit` | `rollingstone.audit` | quorum queue `rollingstone.audit.archive` (dead letters to `rollingstone.audit.dead`) | every service | `rollingstone-audit-service` (Phase 3b) |

Routing keys are `<tenant>.<EventType>` for business events and `<tenant>` for audit events.

Every message carries the AMQP `user_id` of its publisher, which the broker verifies against the authenticated user.
Consumers built on `rollingstone-messaging-starter` refuse any event whose `user_id` is not the source context's
owning service, so an event cannot be forged even by a user with write access to the exchange.

**Adding a service or a consumer:** add its user, permissions and queues here in the same change that adds the
service, with a test that proves what it may and may not do (`BrokerTopologyIT` in `rollingstone-tenant-test` covers every
service user; `BrokerPermissionsIT` in the inventory service covers it in depth).

*Production:* TLS only (port 5671) with a FIPS-validated OpenSSL 3 provider; credentials from the secret manager; no
standing administrator account; a separate broker for the federal environment (DEV-07).

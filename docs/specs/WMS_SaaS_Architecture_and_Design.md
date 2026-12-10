> **Product:** Rollingstone · **Source:** `WMS_SaaS_Architecture_and_Design.pdf` (26 pp.) · **Converted:** 2026-12-09
> **Citation key:** `WMS §NN` (e.g. `WMS §09 "State model"`). Headings keep the source section numbers.
> Original titles and text are preserved; the only content changes are listed in the [Revision note](#revision-note).

REFERENCE ARCHITECTURE / WMS-ADD-001

# Enterprise Warehouse Management SaaS Platform

## Architecture and Design Document

Multi-tenant • Multi-warehouse • Omnichannel fulfillment • Industrial automation

| Document control | Value |
|---|---|
| Version | 1.0 |
| Date | 25 November 2026 |
| Status | Proposed reference design / for review |
| Audience | Enterprise architects, product owners, engineering, security and warehouse operations |

This document defines a conceptual and logical architecture. It is not a certified production design or a vendor-specific implementation specification.

### Revision note

Only the text in the table below differs from the PDF; everything else is the PDF text.

| Rev. | Date | Change | Basis |
|---|---|---|---|
| R1 | 2026-12-09 | The transactional database is MySQL instead of PostgreSQL. | Rollingstone decision; C1 |
| R2 | 2026-12-09 | Version pins: MySQL 8.4 LTS, Java 25 LTS (conditional), Spring Boot 4.1.x / Spring Framework 7, Keycloak 26.x, Spring Security 7. MySQL has no row-level security, so tenant isolation in §02, §18 and §20 is enforced in the application, as `docs/specs/DEVIATIONS.md` DEV-02 requires. | DEV-01, DEV-02 |
| R3 | 2026-12-09 | Quarkus removed: every adapter is a Spring Boot 4.1 service using the shared Rollingstone starters. | DEV-09; C7 |
| R4 | 2026-12-09 | Java version settled at Java 21 LTS: BC-FIPS certificate #4743 (BC-FJA 2.0.0) lists Java 8, 11, 17 and 21, not 25. R2's "Java 25 LTS (conditional)" is replaced. | DEV-01; G18 |
| R5 | 2026-12-10 | The message broker is RabbitMQ 4.x instead of Kafka. The §17 reliability requirements are unchanged; ADR-0005 says how RabbitMQ meets them. | DEV-13; O5 |
| R6 | 2026-12-10 | §17 gains a row of SaaS and reference-data events (tenant, access, facility, master data), so other services can keep their own projections (§03). §16 gains the master-data maintainer and approver roles for the dual approval of sensitive master data (FEDRAMP §11). | Maintainer decisions D1, D3 (Phase 3a plan); ADR-0006; G8, G9 |

| Location | Original text (PDF) | Text in this document | Rev. |
|---|---|---|---|
| §02 diagram, layer "Data and integration" (prose and Mermaid) | PostgreSQL \| Kafka \| Redis \| workflow orchestration | MySQL 8.4 LTS \| RabbitMQ \| Redis \| workflow orchestration | R1, R2, R5 |
| §02 table, row "Data plane" | Transactional PostgreSQL, Kafka events, Redis cache, object storage and analytical projections. | Transactional MySQL 8.4 LTS, RabbitMQ events, Redis cache, object storage and analytical projections. | R1, R2, R5 |
| §17 introduction | Use Kafka for business events and durable workflow orchestration for multi-domain operations. | Use RabbitMQ for business events and durable workflow orchestration for multi-domain operations. | R5 |
| §20 table, row "Services" | Java 21, Spring Boot 3.5+, Spring Cloud Gateway, Quarkus for selected adapters. | Java 21 LTS (see DEV-01), Spring Boot 4.1.x (Spring Framework 7), Spring Cloud Gateway; all adapters as Spring Boot services (no Quarkus, see DEV-09). | R2, R3, R4 |
| §20 table, row "Security" | Keycloak, Spring Security, OPA or equivalent, cloud secret manager and workload identity. | Keycloak 26.x, Spring Security 7, OPA or equivalent, cloud secret manager and workload identity. | R2 |
| §20 table, row "Data and workflow" | PostgreSQL, Kafka, schema registry, Redis, Temporal; OR-Tools or Timefold for optimization. | MySQL 8.4 LTS, RabbitMQ, schema registry, Redis, Temporal; OR-Tools or Timefold for optimization. | R1, R2, R5 |
| §16 table, new row "Master-data maintainer / approver" | (none) | Propose sensitive master-data changes / approve them; never one's own change. | R6 |
| §17 table, new row "SaaS and reference-data events" | (none) | TenantActivated, TenantSuspended, UserScopeChanged, UserDisabled, WarehouseChanged, LocationChanged, ItemChanged, PartnerChanged. | R6 |

- **Java version:** Java 21 LTS (R4). Java 25 was conditional in R2, but is not listed on BC-FIPS certificate #4743 (DEV-01; G18 closed).
- **Superseded text:** the DEV entries in `docs/specs/DEVIATIONS.md` override any spec text they conflict with.
- **Tracking:** consequences are tracked in `docs/analysis/spec-gap-analysis.md` (C1, C7, C10, C11, G8, G9, G18, O5).
- **Quarkus:** removed from §20 by R3 (DEV-09). Keycloak, a vendor component built on Quarkus, is not affected.
- **Message broker:** RabbitMQ replaces Kafka in §02, §17 and §20 (R5; DEV-13). §17 keeps its wording on
  partitions and ordering: ADR-0005 meets "partition ordering by aggregate" with an ordered relay and
  single-active-consumer queues, and "controlled replay" with retained streams.
- **SaaS and reference-data events (R6):** each is a full-state "changed" event keyed by aggregate ID, so a
  consumer can rebuild its projection by replaying the owner's stream from the start. The streams keep these
  events without an age limit (ADR-0005, revision of 2026-12-10). The policy model that consumes the
  `UserScope*` events is ADR-0006.
- **Master-data roles (R6):** the sensitive changes that need dual approval are listed in ADR-0006.

### Table of contents

<!-- Page numbers refer to the source PDF. -->

- [01 Executive summary and scope](#01-executive-summary-and-scope) (p. 3)
- [02 Logical architecture](#02-logical-architecture) (p. 4)
- [03 Business domain decomposition](#03-business-domain-decomposition) (p. 5)
- [04 Facility and master data](#04-facility-and-master-data) (p. 6)
- [05 Inbound execution](#05-inbound-execution) (p. 7)
- [06 Inventory and replenishment](#06-inventory-and-replenishment) (p. 8)
- [07 Outbound order management](#07-outbound-order-management) (p. 9)
- [08 Wave planning and execution I](#08-wave-planning-and-execution-i) (p. 10)
- [09 Wave planning and execution II](#09-wave-planning-and-execution-ii) (p. 11)
- [10 Task management and picking](#10-task-management-and-picking) (p. 12)
- [11 Packing, shipping and returns](#11-packing-shipping-and-returns) (p. 13)
- [12 Material handling and industrial integration](#12-material-handling-and-industrial-integration) (p. 14)
- [13 Handheld and device architecture](#13-handheld-and-device-architecture) (p. 15)
- [14 Multi-tenant SaaS deployment](#14-multi-tenant-saas-deployment) (p. 16)
- [15 Identity, authentication and authorization](#15-identity-authentication-and-authorization) (p. 17)
- [16 Role and permission design](#16-role-and-permission-design) (p. 18)
- [17 Event-driven integration and consistency](#17-event-driven-integration-and-consistency) (p. 19)
- [18 Logical data architecture](#18-logical-data-architecture) (p. 20)
- [19 API and external system contracts](#19-api-and-external-system-contracts) (p. 21)
- [20 Technology and infrastructure design](#20-technology-and-infrastructure-design) (p. 22)
- [21 Resilience, security and operations](#21-resilience-security-and-operations) (p. 23)
- [22 Performance and acceptance criteria](#22-performance-and-acceptance-criteria) (p. 24)
- [23 Control tower, optimization and billing](#23-control-tower-optimization-and-billing) (p. 25)
- [24 Implementation roadmap and open decisions](#24-implementation-roadmap-and-open-decisions) (p. 26)

---

## 01 Executive summary and scope
<!-- p.3 · 01 / ARCHITECTURE & DESIGN -->

The proposed Warehouse Management SaaS platform coordinates a distributed fleet of warehouses serving retail replenishment, direct-to-consumer fulfillment, third-party logistics and interfacility transfers. It owns physical inventory and warehouse execution, while integrating with enterprise order, procurement and transportation systems.

| Capability | Design specification |
|---|---|
| Reference customer | 50 distribution centers; 5,000 stores; 250,000 online orders/day; 500,000 active SKUs; 15,000 workers; 10,000+ connected devices. |
| In scope | Inbound, yard, inventory, wave planning, allocation, labor, picking, packing, shipping, returns, automation, security and fleet visibility. |
| External ownership | ERP: procurement and financial accounting. OMS: customer promises and sourcing. TMS: routing, freight and delivery tracking. |
| Design status | Proposed reference architecture, version 1.0. All volumes, technology choices and service targets require validation. |

Architecture principles: protect inventory correctness; isolate tenants; separate business orchestration from equipment safety; make operational work auditable; support configurable facility workflows.

## 02 Logical architecture
<!-- p.4 · 02 / ARCHITECTURE & DESIGN -->

Use a global control plane and regional execution cells, with warehouse-local edge components. Domain boundaries are logical and need not each become a separately deployed microservice.

**Figure 02-1: Logical architecture layers.** *(Diagram described in text.)* The figure is a vertical stack of six boxes joined by downward arrows, read top to bottom from enterprise systems to physical equipment. Each box has a title and its members:

1. **Enterprise systems**: ERP | OMS | TMS | suppliers | carriers
2. **Experience and access**: Angular portal | Android RF | control tower | API gateway | IAM
3. **Regional WMS services**: Inbound | inventory | waves | allocation | tasks | outbound
4. **Data and integration**: MySQL 8.4 LTS | RabbitMQ | Redis | workflow orchestration
5. **Warehouse edge**: Local queues | WES | WCS | device gateway
6. **Physical execution**: PLC | conveyors | robots | scanners | printers

```mermaid
flowchart TD
    A["Enterprise systems<br/>ERP | OMS | TMS | suppliers | carriers"]
    B["Experience and access<br/>Angular portal | Android RF | control tower | API gateway | IAM"]
    C["Regional WMS services<br/>Inbound | inventory | waves | allocation | tasks | outbound"]
    D["Data and integration<br/>MySQL 8.4 LTS | RabbitMQ | Redis | workflow orchestration"]
    E["Warehouse edge<br/>Local queues | WES | WCS | device gateway"]
    F["Physical execution<br/>PLC | conveyors | robots | scanners | printers"]
    A --> B --> C --> D --> E --> F
```

| Capability | Design specification |
|---|---|
| Control plane | Tenant registry, subscriptions, identity configuration, feature flags, provisioning and region routing. |
| Execution plane | Facility configuration, orders, inventory, wave orchestration, task execution and integrations. |
| Data plane | Transactional MySQL 8.4 LTS, RabbitMQ events, Redis cache, object storage and analytical projections. |
| Edge plane | Durable local task cache, device adapters, equipment integration and bounded offline execution. |

## 03 Business domain decomposition
<!-- p.5 · 03 / ARCHITECTURE & DESIGN -->

Organize capabilities around bounded contexts with explicit data ownership and published contracts.

| Capability | Design specification |
|---|---|
| SaaS and facility | Tenant management, facility management, master data, location management. |
| Inbound | Inbound orders, ASN, yard, dock scheduling, receiving, quality, putaway. |
| Inventory | Inventory ledger, balances, reservations, replenishment, counting and adjustments. |
| Outbound planning | Outbound orders, wave planning, allocation, task management, cartonization. |
| Outbound execution | Picking, packing, sortation, load planning, shipping, returns. |
| Operational enablement | Labor, equipment integration, device management, security, analytics and billing. |

Each domain owns its write model. Cross-domain reporting uses event-fed projections rather than direct writes into another domain's database.

## 04 Facility and master data
<!-- p.6 · 04 / ARCHITECTURE & DESIGN -->

A facility is the authoritative operational boundary for locations, inventory, tasks and equipment. Tenant and inventory-owner scopes apply to every relevant record.

| Capability | Design specification |
|---|---|
| Hierarchy | Tenant > warehouse > building > zone > aisle > rack/bay > level/bin. |
| Location attributes | Capacity, dimensions, weight, temperature, hazard class, pick sequence, equipment accessibility and status. |
| Product master | SKU, GTIN/barcodes, UOM conversions, case/pallet configuration, dimensions, weight, lot and serial requirements. |
| Business partners | Suppliers, stores, inventory owners, carriers, customer destinations and service calendars. |
| Physical zones | Receiving, QC, quarantine, reserve, forward pick, cross-dock, automation, packing, staging, shipping and returns. |
| Configuration | Versioned facility rules, effective dates, approval and audit; validate changes against open work. |

## 05 Inbound execution
<!-- p.7 · 05 / ARCHITECTURE & DESIGN -->

Inbound processing starts with expected supply and ends with verified stock disposition and physical storage or cross-dock staging.

| Capability | Design specification |
|---|---|
| 01–03 | Import purchase/transfer order; validate ASN and handling units; schedule dock appointment. |
| 04–06 | Check in trailer; assign dock; unload and scan pallet/carton SSCC or LPN. |
| 07–09 | Match expected quantities; record discrepancies; perform inspection and assign disposition. |
| 10–12 | Post receipt; create directed putaway or cross-dock work; confirm destination and notify ERP. |
| Exceptions | Overage, shortage, unknown SKU, damage, duplicate ASN, missing lot, expired product and blocked dock. |
| Putaway rules | ABC velocity, capacity, compatibility, temperature, FEFO, consolidation, travel and equipment constraints. |

Receipt does not automatically imply sellable stock. Availability depends on disposition, location eligibility and applicable inspection policy.

## 06 Inventory and replenishment
<!-- p.8 · 06 / ARCHITECTURE & DESIGN -->

Inventory is the transactional foundation. Maintain a balance projection and an append-only movement ledger, updated in the same local transaction.

| Capability | Design specification |
|---|---|
| Balance identity | Tenant, warehouse, owner, SKU, location, LPN, lot, serial where applicable, disposition and UOM. |
| Quantity model | Track on-hand, reserved, picked and available quantities without double-counting overlapping states. |
| Reservation | Atomic conditional update with version or row locking; unique reservation ID and idempotency key. |
| Movement | Record source, destination, quantity, actor/device, reason, timestamp and originating task. |
| Replenishment | Min/max, demand-driven and emergency replenishment; enforce task dependencies before dependent picks. |
| Inventory control | Blind cycle counts, recounts, adjustment approvals, quarantine, recall and lot traceability. |
| Concurrency example | Two waves request 700 and 500 units against 1,000 available. At most 1,000 may be reserved; residual demand is backordered or replanned. |

Never use cache locks alone as the correctness mechanism. Inventory adjustments require controlled authorization and reconciliation.

## 07 Outbound order management
<!-- p.9 · 07 / ARCHITECTURE & DESIGN -->

Support retail and e-commerce demand through a shared order model with channel-specific fulfillment policies.

| Capability | Design specification |
|---|---|
| Retail replenishment | Pallet/case/each quantities; store delivery calendars; route consolidation; store-specific labels; FTL/LTL dispatch. |
| E-commerce | Piece picking, individual parcels, delivery promise, carrier cutoff, parcel label and tracking. |
| Order intake | Validate external ID, version, destination, SKU, UOM, quantity, priority and requested ship date. |
| Order lifecycle | Received > validated > eligible > allocated > released > picking > packed > shipped; exceptions and partial shipments tracked at line level. |
| Order amendments | Reject or compensate changes against already executed work; preserve external version and audit history. |
| Waveless execution | Continuously release eligible orders under capacity and priority constraints using the same reservation and task controls. |

## 08 Wave planning and execution I
<!-- p.10 · 08 / ARCHITECTURE & DESIGN -->

A wave is a controlled batch of eligible outbound demand. The planner simulates feasibility before making transactional inventory commitments.

| Capability | Design specification |
|---|---|
| 01–03 | Ingest and validate orders; determine eligibility; select a versioned wave template. |
| 04–06 | Group by route/channel/priority; aggregate SKU demand; simulate eligible inventory sources. |
| 07–09 | Analyze shortages; calculate replenishment; estimate labor by zone and work type. |
| 10–12 | Check equipment and workstation capacity; estimate cartonization; validate dispatch cutoffs. |
| 13–15 | Optimize grouping and sequencing; review plan; approve manually or through policy. |
| Templates | Morning retail, route-based, full pallet, case pick, express parcel, cold chain, cross-dock, promotion and emergency. |
| Planning outputs | Order membership, candidate inventory, shortage report, projected work, resource requirements and expected completion. |

Simulation is non-binding. Revalidate availability and order eligibility at allocation time; preserve the plan version and rule inputs.

## 09 Wave planning and execution II
<!-- p.11 · 09 / ARCHITECTURE & DESIGN -->

Release is a durable orchestration process. Tasks become executable only after required reservations and dependencies are established.

| Capability | Design specification |
|---|---|
| 16–18 | Reserve stock atomically; generate replenishment and pick tasks; sequence work by zone, travel and priority. |
| 19–21 | Release executable work; assign human or equipment resources; monitor progress and bottlenecks. |
| 22–24 | Handle short picks, damage and equipment failure; consolidate and pack; stage and load. |
| 25–26 | Confirm shipments; reconcile actual versus planned quantities and close resolved work. |
| State model | Created > Planning > Planned > Approved > Allocating > Allocated > Released > Executing > Reconciliation > Closed. |
| Failure states | PlanningFailed, AllocationFailed, Suspended and Cancelled; retries use stable identifiers. |
| Compensation | Cancel unstarted tasks, release unused reservations and generate corrective work for completed physical movements. |

Example wave: 500 stores, 2,500 orders, 45,000 lines, 180,000 units and 240 pickers. At 45 lines/hour and 85% utilization, estimated picking time is 4.90 hours. Packing and replenishment capacity must be evaluated separately.

## 10 Task management and picking
<!-- p.12 · 10 / ARCHITECTURE & DESIGN -->

Represent physical work using a common task contract, with specialized payloads for each operation.

| Capability | Design specification |
|---|---|
| Task attributes | Tenant, facility, type, priority, source, destination, quantity, UOM, dependencies, eligibility, assignment, lease and version. |
| Lifecycle | Created > Ready > Assigned > InProgress > Completed; alternate states Blocked, Failed, Cancelled. |
| Picking modes | Discrete, batch, cluster, zone, pallet, case, piece and goods-to-person. |
| Assignment | Match shift, certification, zone access, equipment compatibility, proximity and workload. |
| Execution | Scan source, item/LPN, quantity and destination; validate every confirmation; record partial completion. |
| Exceptions | Short pick, damaged stock, wrong barcode, inaccessible bin, lost device or expired assignment. |
| Labor | Track work standards, productive time, staffing forecasts and task interleaving; apply privacy and workforce policies. |

## 11 Packing, shipping and returns
<!-- p.13 · 11 / ARCHITECTURE & DESIGN -->

Outbound execution verifies the physical contents of shipments before inventory leaves the warehouse.

| Capability | Design specification |
|---|---|
| Cartonization | Choose packaging using dimensions, weight, compatibility, fragility and carrier restrictions. |
| Packing | Verify SKU and quantity, record carton contents, print labels and capture weight/dimensions. |
| Sortation and staging | Route cartons to store, route, carrier or shipment staging lane; reconcile missing units. |
| Loading | Validate trailer, dock, shipment, stop sequence, capacity, seal and load completeness. |
| Ship confirmation | Post inventory issue and publish shipment confirmation, ASN, BOL or parcel manifest as appropriate. |
| Delivery | TMS/carrier supplies tracking and proof of delivery; WMS retains shipment references and exception status. |
| Returns | Authorize or identify return, receive, inspect, disposition to sellable/quarantine/repair/disposal and notify OMS/ERP. |

## 12 Material handling and industrial integration
<!-- p.14 · 12 / ARCHITECTURE & DESIGN -->

Use a dedicated integration boundary. Safety interlocks and deterministic equipment control remain local, independent of cloud connectivity.

**Figure 12-1: Command flow from business task to physical completion.** *(Diagram described in text.)* The figure is a vertical chain of four boxes joined by downward arrows. It shows a business-level movement request passing through the edge orchestration layer to local equipment control, then coming back as completion feedback that posts inventory:

1. **WMS business task**: Move LPN from source to destination
2. **Edge / WES**: Validate and dispatch command
3. **WCS / PLC**: Execute locally and verify sensor state
4. **Completion feedback**: Correlate confirmed movement and post inventory

```mermaid
flowchart TD
    A["WMS business task<br/>Move LPN from source to destination"]
    B["Edge / WES<br/>Validate and dispatch command"]
    C["WCS / PLC<br/>Execute locally and verify sensor state"]
    D["Completion feedback<br/>Correlate confirmed movement and post inventory"]
    A --> B --> C --> D
```

| Capability | Design specification |
|---|---|
| WMS | Business intent, inventory ownership, task and shipment state. |
| WES | Dynamic work orchestration, resource balancing and automation release. |
| WCS | Equipment routing, conveyor and sorter coordination. |
| PLC | Sensors, motors, actuators and safety-related control through appropriately engineered systems. |
| Equipment | Conveyors, sorters, AS/RS, AMR/AGV, pick-to-light, palletizers, DWS and print/apply. |
| Protocols | REST, MQTT, AMQP, OPC UA, vendor TCP, Modbus TCP, EtherNet/IP, PROFINET and compatible VDA 5050 interfaces. |
| Command contract | Command ID, correlation ID, handling unit, destination, acknowledgement, completion, timeout and error code. |

Acknowledgement is not physical completion. On ambiguous timeout, query equipment state and reconcile before retrying a movement.

## 13 Handheld and device architecture
<!-- p.15 · 13 / ARCHITECTURE & DESIGN -->

Provide a native Android RF application for rugged scanners, wearable devices and forklift terminals, with vendor-specific barcode adapters.

| Capability | Design specification |
|---|---|
| Menus | Receiving, putaway, replenishment, picking, counting, packing, shipping, exceptions and work queue. |
| Directed pick | Authenticate worker; obtain task; scan source; scan item; confirm quantity; scan destination; submit completion. |
| Validation | Server validates assignment, facility, SKU, location, quantity, reservation and task version. |
| Device integration | Zebra/Honeywell/Datalogic SDK or intent-based scanning; printer adapters; GS1 barcode parsing. |
| Security | MDM enrollment, kiosk mode, device certificate, encryption, remote revocation and per-user session. |
| Offline | Only delegated work; durable local queue, unique transaction IDs, replay protection and conflict handling. |
| UX | Large controls, glove-friendly interaction, audible/haptic feedback, clear exception paths and minimal typing. |

## 14 Multi-tenant SaaS deployment
<!-- p.16 · 14 / ARCHITECTURE & DESIGN -->

Adopt regional cells to limit blast radius and support data residency. Each warehouse has one authoritative write region.

**Figure 14-1: Multi-tenant deployment topology.** *(Diagram described in text.)* The figure is a vertical chain of four boxes joined by downward arrows. A single global control plane routes to regions, regions host independent execution cells, and cells serve the physical warehouse fleet:

1. **Global control plane**: Tenant registry | identity configuration | billing
2. **Regional routing**: US | Europe | Asia
3. **Independent execution cells**: WMS services | tenant-scoped data | event streams
4. **Warehouse fleet**: Edge gateways | RF devices | automation

```mermaid
flowchart TD
    A["Global control plane<br/>Tenant registry | identity configuration | billing"]
    B["Regional routing<br/>US | Europe | Asia"]
    C["Independent execution cells<br/>WMS services | tenant-scoped data | event streams"]
    D["Warehouse fleet<br/>Edge gateways | RF devices | automation"]
    A --> B --> C --> D
```

| Capability | Design specification |
|---|---|
| Standard tier | Shared application cell and logically isolated tenant data. |
| Professional tier | Shared compute with dedicated tenant database. |
| Enterprise tier | Dedicated execution cell and configurable regional placement. |
| Regulated tier | Dedicated infrastructure and additional validated security controls. |
| Isolation | Enforce tenant scope in API, database, cache, messaging, object storage, logs and backups. |
| Provisioning | Create tenant identity configuration, cell mapping, database scope, keys, quotas and baseline facility configuration. |
| Failover | Fence old writers before promoting a recovery region; reconcile pending edge events before resuming conflicting work. |

## 15 Identity, authentication and authorization
<!-- p.17 · 15 / ARCHITECTURE & DESIGN -->

Use Keycloak for identity and federation, Spring Security for enforcement and a policy layer for contextual access. Deny by default.

| Capability | Design specification |
|---|---|
| Human access | OIDC authorization code with PKCE for public clients; enterprise SAML/OIDC federation; privileged phishing-resistant MFA. |
| Machine access | OAuth2 client credentials with scoped audience; mTLS for edge gateways; workload identity for services. |
| Scope model | Tenant, facility, owner, zone and operation; derive from verified identity and authoritative assignments. |
| Policy checks | Role plus facility membership, task assignment, shift, certification, device trust and transaction thresholds. |
| Separation of duties | Planner cannot approve own restricted wave; high-risk inventory adjustments require independent approval. |
| Audit | Record subject, device, tenant, action, resource, outcome, policy version, correlation ID and timestamp. |
| Lifecycle | Provisioning, deprovisioning, session revocation, key rotation, emergency access and periodic entitlement review. |

## 16 Role and permission design
<!-- p.18 · 16 / ARCHITECTURE & DESIGN -->

The following matrix is illustrative; every grant remains subject to tenant, facility and contextual authorization.

| Capability | Design specification |
|---|---|
| Tenant administrator | Manage tenant users and configuration; no automatic inventory execution privilege. |
| Network director | Read fleet-wide operational data within tenant. |
| Wave planner | Create, simulate and submit waves; no self-approval. |
| Wave approver | Approve/release eligible waves; suspend and reconcile under policy. |
| Inbound/outbound supervisor | Manage assigned facility work queues and operational exceptions. |
| Picker / packer / receiver | Execute assigned tasks only; no unrestricted inventory adjustment. |
| Forklift operator | Execute certified equipment and zone-specific movement tasks. |
| Inventory controller | Count, reconcile and request/approve adjustments according to threshold and separation of duties. |
| Quality inspector | Record inspection and authorized disposition changes. |
| Equipment engineer | Maintain integration configuration; no implicit business inventory write access. |
| Auditor / integration client | Read authorized audit records / invoke explicitly scoped machine APIs. |
| Master-data maintainer / approver | Propose sensitive master-data changes / approve them; never one's own change. |

## 17 Event-driven integration and consistency
<!-- p.19 · 17 / ARCHITECTURE & DESIGN -->

Use RabbitMQ for business events and durable workflow orchestration for multi-domain operations. Delivery is at least once; consumers must be idempotent.

| Capability | Design specification |
|---|---|
| Inbound events | PurchaseOrderReceived, ASNReceived, InventoryReceived, PutawayCompleted. |
| Outbound events | OutboundOrderCreated, WavePlanned, WaveApproved, InventoryAllocated, WaveReleased. |
| Execution events | ReplenishmentCompleted, PickCompleted, ShortPickReported, CartonPacked, ShipmentConfirmed. |
| Equipment events | MovementCompleted, EquipmentUnavailable, CommandFailed. |
| SaaS and reference-data events | TenantActivated, TenantSuspended, UserScopeChanged, UserDisabled, WarehouseChanged, LocationChanged, ItemChanged, PartnerChanged. |
| Event envelope | Event ID, type, schema version, tenant, facility, aggregate ID/version, timestamp, correlation and causation IDs. |
| Reliability | Transactional outbox, inbox/deduplication, partition ordering by aggregate, retry, dead-letter and controlled replay. |
| Saga | Reserve inventory, create tasks, release wave; compensate unused reservations and unstarted tasks on failure. |

Do not promise end-to-end exactly-once physical execution. A completed movement requires reconciliation, not database rollback.

## 18 Logical data architecture
<!-- p.20 · 18 / ARCHITECTURE & DESIGN -->

Use relational transactional stores for authoritative state and event-fed analytical projections for fleet reporting.

| Capability | Design specification |
|---|---|
| Facility | Tenant 1:N Warehouse; Warehouse 1:N Location; SKU and packaging master. |
| Inventory | Location 1:N InventoryBalance; InventoryBalance 1:N Reservation; immutable InventoryTransaction; LPN and Lot. |
| Orders | OutboundOrder 1:N OrderLine; PurchaseOrder 1:N PurchaseOrderLine; ASN, Receipt and ReceiptLine. |
| Waves | WaveTemplate 1:N Wave; WaveOrder associates orders/lines with waves; reservation references demand. |
| Tasks | Wave 1:N Task; TaskDependency; TaskAssignment; Worker, Shift, Certification. |
| Shipping | Load 1:N Shipment; Shipment 1:N Carton; Carton 1:N CartonLine; Route and Stop. |
| Equipment and security | Equipment, EquipmentCommand, EquipmentEvent, Role, Permission, UserScope, AuditEvent. |

Use tenant-aware unique keys and indexes; partition high-volume ledger/event tables after measurement. Cross-service references are identifiers, not cross-database foreign keys.

## 19 API and external system contracts
<!-- p.21 · 19 / ARCHITECTURE & DESIGN -->

Publish versioned OpenAPI and AsyncAPI specifications. Support EDI where trading partners require it.

| Capability | Design specification |
|---|---|
| ERP / supplier | Purchase orders, ASN, receipt confirmation, inventory adjustments; EDI 850/856/861 where agreed. |
| OMS | Fulfillment order create/update/cancel, inventory availability and shipment confirmation. |
| TMS / carrier | Load and route assignment, shipping labels, manifests, tracking and proof of delivery. |
| Example endpoints | `POST /v1/outbound-orders`; `POST /v1/waves`; `POST /v1/waves/{id}/release`; `POST /v1/tasks/{id}/confirm`. |
| Request controls | OAuth scopes, tenant validation, idempotency key, correlation ID, schema validation and rate limits. |
| Concurrency | Use expected version or If-Match for mutable resources; return explicit conflict and validation errors. |
| Contract testing | Consumer-driven contracts, replay fixtures, sandbox adapters and version compatibility tests. |

## 20 Technology and infrastructure design
<!-- p.22 · 20 / ARCHITECTURE & DESIGN -->

The reference stack favors Java-based enterprise services and Kubernetes, with Google Cloud as an illustrative initial hosting environment.

| Capability | Design specification |
|---|---|
| Experience | Angular/TypeScript; native Android/Kotlin; RF scanner SDKs. |
| Services | Java 21 LTS (see DEV-01), Spring Boot 4.1.x (Spring Framework 7), Spring Cloud Gateway; all adapters as Spring Boot services (no Quarkus, see DEV-09). |
| Security | Keycloak 26.x, Spring Security 7, OPA or equivalent, cloud secret manager and workload identity. |
| Data and workflow | MySQL 8.4 LTS, RabbitMQ, schema registry, Redis, Temporal; OR-Tools or Timefold for optimization. |
| Cloud | GKE, regional managed database, object storage, load balancers, private networking and BigQuery analytics. |
| Edge | Linux containers or K3s, durable local storage, MQTT and vendor WCS adapters. |
| Delivery | Terraform, Argo CD, CI/CD, signed images, dependency scanning and staged rollout. |
| Observability | OpenTelemetry, Prometheus, Grafana and centralized log analytics. |

## 21 Resilience, security and operations
<!-- p.23 · 21 / ARCHITECTURE & DESIGN -->

Warehouse continuity requires explicit failure policies and operational runbooks, not merely redundant cloud infrastructure.

| Capability | Design specification |
|---|---|
| WAN outage | Continue only previously delegated work; persist events locally; suspend conflicting new allocations. |
| Reconnect | Replay with stable IDs, validate versions, reconcile physical state and escalate conflicts. |
| Regional outage | Restore/fail over with writer fencing, verified backups and recovery drills. |
| OT security | Segment IT/OT networks, restrict gateway traffic, certificate rotation, vendor access controls and local safety validation. |
| Observability | Track task latency, event lag, allocation conflicts, equipment failures, queue depth and shipment cutoff risk. |
| Incident response | Facility-specific degraded-mode procedures, escalation ownership and audit evidence. |
| Privacy | Minimize customer PII and worker telemetry; enforce retention, access and deletion policies. |

## 22 Performance and acceptance criteria
<!-- p.24 · 22 / ARCHITECTURE & DESIGN -->

These are proposed service objectives, not measured capabilities. Validate against realistic peak workloads, device networks and automation vendors.

| Capability | Design specification |
|---|---|
| Availability | 99.99% execution service target; define measurement boundary and exclusions. |
| Latency | RF confirmation p95 under 300 ms and standard API p95 under 500 ms under agreed network/load conditions. |
| Recovery | Regional RPO <= 5 minutes; RTO <= 30 minutes; validate data loss and edge reconciliation. |
| Scale | Test 5x normal peak, concurrent waves, hot SKUs, bursty scans and large order imports. |
| Correctness | No over-allocation, no duplicate movement posting, no cross-tenant access and traceable stock changes. |
| Acceptance scenarios | Partial receipt, short pick, cancelled released order, concurrent allocation, device replay, equipment timeout, WAN outage and regional failover. |
| Accessibility | WCAG 2.2 AA target for applicable web interfaces; validate RF usability in warehouse conditions. |

## 23 Control tower, optimization and billing
<!-- p.25 · 23 / ARCHITECTURE & DESIGN -->

Provide fleet-level operational visibility without coupling analytical workloads to transactional execution.

| Capability | Design specification |
|---|---|
| Control tower | Drill down region > facility > zone > wave > order > task > equipment. |
| KPIs | On-time shipment, inventory accuracy, order throughput, pick productivity, dock dwell, backlog and equipment availability. |
| Optimization | Demand forecasts, slotting, wave constraints, pick paths, labor forecasts, cartonization and congestion modeling. |
| AI assistant | Authorized read and diagnostic tools; proposed actions pass deterministic validation and approval. |
| Billing | Tenant/facility subscriptions, fulfilled orders, active users, premium optimization, automation modules and dedicated infrastructure. |
| Metering | Idempotent asynchronous usage events; billing failure must not interrupt safety-critical execution. |

## 24 Implementation roadmap and open decisions
<!-- p.26 · 24 / ARCHITECTURE & DESIGN -->

Deliver vertically integrated business capabilities in phases. Each phase requires functional, security and operational acceptance.

| Capability | Design specification |
|---|---|
| 01–03 | SaaS foundation; facility and inventory model; inbound execution. |
| 04–06 | Inventory control and replenishment; outbound orders; wave planning and allocation. |
| 07–09 | Picking and packing; shipping and TMS; MHE/edge integration and simulators. |
| 10–12 | Fleet control tower; advanced optimization; commercial SaaS maturity. |
| Open decisions | Customer-specific throughput, SKU mix, automation vendors, regulatory obligations, cloud regions, tenancy tier and offline authority. |
| Required next artifacts | BPMN catalog, detailed schemas, API/event contracts, security threat model, vendor interface specifications, test plan and cost model. |

Approval gate: business operations, enterprise architecture, security, infrastructure, warehouse automation and product owners must review the design before implementation. No production certification or vendor compatibility is asserted.

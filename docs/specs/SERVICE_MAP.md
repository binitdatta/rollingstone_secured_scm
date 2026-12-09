# Rollingstone: Service map and data ownership

> **Product:** Rollingstone · **Status:** Authoritative, part of the `docs/specs/*.md` source of truth (adopted by **DEV-08**) · **Cite as:** `MAP <service>`, e.g. `MAP rollingstone-inventory-service`
> **Applies to:** both the federal environment and the commercial deployment (DEV-07). Each environment runs its own separate instance of every service.

This map assigns every bounded context named in WMS §03 (and the rest of the WMS spec) or FEDRAMP §2/§11, plus the contexts a complete WMS needs that the specs leave out, to **exactly one owning service**.

**Citation convention:** a bare `§NN` belongs to the most recent `WMS` or `FEDRAMP` prefix in the same cell.

## 1. Ownership rules (DEV-08)

1. **One owner per context.**
   - One bounded context has one owning service, which owns its own MySQL 8.4 LTS schema `rollingstone_<context>`.
   - Each owning service has its own MySQL user, Keycloak client (per realm, see G15) and k8s service account.
2. **Only the owner writes its data** (WMS §03, §18).
   - Other services change it only through the owner's API, using idempotency keys and If-Match (WMS §19), or by publishing events the owner consumes.
   - Cross-context reads use events and projections that the consumer owns.
   - There are no cross-service foreign keys.
3. **Single writers for the core aggregates:**
   - `rollingstone-inventory-service` is the only writer of balances, the ledger and reservations (WMS §06).
   - `rollingstone-wave-planning-service` is the only writer of the Wave aggregate across its whole state model, Created through Closed, including the failure states (WMS §09). It hosts the release saga in Temporal (WMS §17 "Saga").
   - `rollingstone-execution-service` is the only writer of Tasks (WMS §10).
   - `rollingstone-order-service` is the only writer of Orders. It advances the order lifecycle (WMS §07) from other services' events.
4. **Approvals stay in the owning domain:**
   - wave approval in wave planning
   - inventory adjustments in inventory control
   - sensitive master data in master data (dual approval)
   
   AI proposals go through the target domain's normal validation and approval flow (WMS §23 "AI assistant"; FEDRAMP §18).
5. **Source column values:**

| Source | Meaning |
|---|---|
| **Spec** | Specified in WMS and/or FEDRAMP. |
| **Spec (thin)** | Named in the spec with little detail. A detailed spec section is needed before behavior is built (G19). |
| **FEDRAMP only** | In scope through FEDRAMP §2/§11 and DEV-07. The WMS spec treats it as an external system. |
| **Proposed — not in spec** | Needed for a complete WMS but absent from both specs. The service boundary is reserved here, but a spec section must be approved before any behavior is built (G19). |

## 2. Service map

| # | Bounded context | Owning service | Source | Data owned (write model) | Implements | WMS §17 events published |
|---|---|---|---|---|---|---|
| 1 | Tenant & subscription | `rollingstone-tenant-service` | Spec | Tenant, tier, subscription, cell mapping, feature flags, trusted-issuer allowlist, provisioning state | WMS §02 "Control plane", §03 "SaaS and facility", §14; FEDRAMP §3, §8; DEV-03, DEV-07 | — |
| 2 | Access & authorization | `rollingstone-access-service` (Keycloak owns credentials and sessions) | Spec | Role, Permission, UserScope (tenant/organization/business unit/facility/zone/owner), entitlement reviews, JIT elevation requests | WMS §15, §16, §18 "Equipment and security"; FEDRAMP §4, §5, §11 "Policy dimensions"; G8, G9 | — |
| 3 | Facility & location | `rollingstone-facility-service` | Spec | Warehouse, building, zone, aisle, rack/bay, level/bin Location; location attributes; physical zones; versioned facility rules | WMS §03 "SaaS and facility", §04 "Hierarchy", "Location attributes", "Physical zones", "Configuration", §18 "Facility" | — |
| 4 | Product & partner master data | `rollingstone-masterdata-service` | Spec | SKU, GTIN/barcodes, UOM conversions, case/pallet configuration, lot/serial rules; BusinessPartner (suppliers, stores, inventory owners, carriers, destinations, service calendars); dual-approval records | WMS §04 "Product master", "Business partners", §18 "Facility"; FEDRAMP §11 "Orders and suppliers" | — |
| 5 | Device management | `rollingstone-device-service` | Spec | Device, MDM enrollment, device-certificate binding, remote revocation, device trust state | WMS §03 "Operational enablement", §13 "Security"; DEV-05 | — |
| 6 | Inbound & receiving (quality inspection, putaway decision, cross-dock) | `rollingstone-inbound-service` | Spec | ASN, Receipt, ReceiptLine, discrepancy, inspection and disposition, putaway/cross-dock decision | WMS §03 "Inbound", §05, §18 "Orders" | ASNReceived |
| 7 | Yard & dock | `rollingstone-yard-service` | Spec (thin) | Dock appointment, trailer check-in and yard visit, dock-door assignment, yard moves, dock dwell | WMS §03 "Inbound" ("yard, dock scheduling"), §05 01–06, §11 "Loading", §23 "KPIs" (dock dwell) | — |
| 8 | Inventory ledger & reservations | `rollingstone-inventory-service` | Spec | InventoryBalance, InventoryTransaction (append-only ledger), Reservation, LPN, Lot, serial; posting of receipts, issues and approved adjustments | WMS §03 "Inventory", §06 "Balance identity", "Quantity model", "Reservation", "Movement", "Concurrency example", §09 16, §18 "Inventory" | InventoryReceived, InventoryAllocated |
| 9 | Replenishment | `rollingstone-replenishment-service` | Spec | Min/max rules, demand-driven and emergency triggers, replenishment requests (tasks are created by execution) | WMS §06 "Replenishment", §08 07–09, §09 17 | — |
| 10 | Inventory control (cycle counting, adjustments, holds, recall) | `rollingstone-inventory-control-service` | Spec | Count plans and results (blind counts, recounts), adjustment requests and approvals, quarantine/hold, recall, lot traceability queries | WMS §03 "Inventory" ("counting and adjustments"), §06 "Inventory control", §16 "Inventory controller", "Quality inspector" | — |
| 11 | Order management | `rollingstone-order-service` | Spec + FEDRAMP | OutboundOrder, OrderLine (lifecycle), amendments, PurchaseOrder, PurchaseOrderLine, transfer orders, approval limits | WMS §03 "Outbound planning", §07, §18 "Orders", §19 "OMS", "ERP / supplier"; FEDRAMP §2, §11 "Orders and suppliers"; DEV-07 | OutboundOrderCreated, PurchaseOrderReceived |
| 12 | Wave planning & release | `rollingstone-wave-planning-service` | Spec | WaveTemplate, Wave (full state model and failure states), WaveOrder, plan versions and rule inputs, allocation decisions, waveless release policy | WMS §03 "Outbound planning", §07 "Waveless execution", §08, §09, §17 "Saga", §19 `POST /v1/waves`, `POST /v1/waves/{id}/release` | WavePlanned, WaveApproved, WaveReleased |
| 13 | Task management & execution (pick, putaway, replenishment, count and move tasks) | `rollingstone-execution-service` | Spec | Task, TaskDependency, TaskAssignment, leases, task exceptions | WMS §03 "Outbound execution", §09 19–24, §10 (except "Labor"), §13 "Directed pick", "Validation", §19 `POST /v1/tasks/{id}/confirm` | PickCompleted, ShortPickReported, ReplenishmentCompleted, PutawayCompleted |
| 14 | Optimization (slotting, cartonization, pick paths, wave constraints, demand/labor forecasts, congestion) | `rollingstone-optimization-service` | Spec (thin for slotting) | Solver configurations, runs and recommendations only. Approved slotting moves execute as tasks. | WMS §03 "Outbound planning" (cartonization), §08 10–15, §11 "Cartonization", §20 "Data and workflow" (OR-Tools/Timefold), §23 "Optimization" | — |
| 15 | Pack, sort, stage, load & ship | `rollingstone-shipping-service` | Spec | Carton, CartonLine, Shipment, Load, seal, label/BOL/parcel-manifest records | WMS §03 "Outbound execution", §09 22–25, §11 "Packing", "Sortation and staging", "Loading", "Ship confirmation", §18 "Shipping" | CartonPacked, ShipmentConfirmed |
| 16 | Transportation | `rollingstone-transportation-service` | FEDRAMP only | Route, Stop, carrier selection and tender, tracking, proof of delivery, carrier-specific shipment access | FEDRAMP §2, §11 "Transportation"; WMS §11 "Delivery", §18 "Shipping" (Route, Stop), §19 "TMS / carrier"; DEV-07 | — |
| 17 | Returns | `rollingstone-returns-service` | Spec | Return authorization, return receipt, inspection, disposition (sellable/quarantine/repair/disposal) | WMS §03 "Outbound execution", §11 "Returns" | — |
| 18 | Labor management | `rollingstone-labor-service` | Spec (thin) | Worker (operational profile), Shift, Certification, work standards, productive time, staffing forecasts | WMS §03 "Operational enablement", §10 "Labor", "Assignment", §18 "Tasks" (Worker, Shift, Certification); C12, C13 | — |
| 19 | Equipment integration (cloud side) | `rollingstone-equipment-service` | Spec | Equipment, EquipmentCommand, EquipmentEvent, command contract, reconciliation state | WMS §12, §17 "Equipment events", §18 "Equipment and security" | MovementCompleted, EquipmentUnavailable, CommandFailed |
| 20 | Edge execution (WES + device gateway, one per site) | `rollingstone-edge-service` | Spec | Local task cache, durable local queue, WES orchestration, protocol adapters (REST, MQTT, OPC UA, VDA 5050, vendor) | WMS §02 "Edge plane", §12 "WES", "Protocols", §13 "Offline", §20 "Edge", §21 "WAN outage", "Reconnect", "OT security"; DEV-05, DEV-09; G3 | — |
| 21 | Integration & EDI | `rollingstone-integration-service` | Spec | Partner endpoints, CA-3 interconnection records, message tracking, EDI 850/856/861 translation, AS2/SFTP, webhook signing | WMS §19 "ERP / supplier", "OMS", "TMS / carrier", "Contract testing"; FEDRAMP §12 "Partners"; DEV-07, DEV-10; G14 | — |
| 22 | Ingress (infrastructure, not a bounded context) | `rollingstone-api-gateway` (Spring Cloud Gateway) | Spec | Routes, rate limits and interconnection routing only. No business data. | WMS §02, §19 "Request controls", §20 "Services"; FEDRAMP §2 "Perimeter"; DEV-07 | — |
| 23 | Control tower & analytics (business monitoring) | `rollingstone-control-tower-service` | Spec | Event-fed projections only (no authoritative state), KPIs, drill-down, shipment-cutoff risk, DLP-controlled exports | WMS §03 "Operational enablement" (analytics), §09 21, §18, §21 "Observability" (business signals), §23 "Control tower", "KPIs"; FEDRAMP §2, §11 "Finance and exports" | — |
| 24 | Audit | `rollingstone-audit-service` | Spec | AuditEvent central protected archive (authoritative, per the G6 recommendation), ingestion validation, authorized audit queries | FEDRAMP §10; WMS §15 "Audit", §16 "Auditor / integration client", §18 "Equipment and security" (AuditEvent) | — |
| 25 | Continuous compliance | `rollingstone-compliance-service` | Spec | Evidence collectors, KSI and control validations, protected evidence repository | FEDRAMP §19, §21 | — |
| 26 | SaaS billing & metering | `rollingstone-billing-service` | Spec | Idempotent usage events, subscription charges, invoices (maker-checker) | WMS §03 "Operational enablement" (billing), §23 "Billing", "Metering"; FEDRAMP §11 "Finance and exports"; G10 | — |
| 27 | 3PL client billing | `rollingstone-3pl-billing-service` | **Proposed — not in spec** | Rate cards per inventory owner; storage, handling and VAS charges; invoice runs (consumes ledger and shipping events) | None yet (G19) | — |
| 28 | Value-added services / kitting | `rollingstone-vas-service` | **Proposed — not in spec** | Kit bills of material, VAS work orders (physical work runs as execution tasks) | None yet (G19) | — |
| 29 | Agentic chatbots | `rollingstone_chatbot` (Python Flask behind Gunicorn) | Spec | Conversation state and tenant-isolated retrieval only. No business state; it calls the Spring APIs. | WMS §23 "AI assistant"; FEDRAMP §6, §18; DEV-11; G2 | — |
| 30 | AI workforce (AI employees) | `rollingstone-ai-workforce-service` | **Proposed — not in spec** | AgentProfile (one Keycloak client per agent), role grants, autonomy thresholds, approval queue, kill switch | FEDRAMP §18 (agent identity, human approval); DEV-11; G1 | — |

**Totals:**
- 28 Spring Boot services (rows 1–21 and 23–30, except row 29).
- 1 Spring Cloud Gateway (row 22).
- 1 Flask application (row 29).

Every WMS §17 event has exactly one publisher. Every WMS §18 entity has exactly one owning row.

**Contexts that are named in the spec, though thinly:**
- labor management (row 18)
- yard management (row 7)
- slotting (row 14)
- cycle counting (row 10)
- returns (row 17)

## 3. Monitoring: three separate concerns (resolves G4)

| Concern | What it is | Owner | Implements |
|---|---|---|---|
| **Business control tower** | Fleet visibility, KPIs, wave/order/task progress, bottlenecks, cutoff risk. This is the platform's "monitoring" service. | `rollingstone-control-tower-service` (row 23) | WMS §09 21, §23 |
| **Technical observability** | Metrics, traces and logs for task latency, event lag, queue depth, error rates and saturation. Not a Rollingstone service: it is the platform stack, fed by `rollingstone-observability-starter` in every service. | Platform/SRE | WMS §20 "Observability", §21 "Observability"; FEDRAMP §6 "Runtime" |
| **Security operations** | Audit pipeline and archive, SIEM/SOC detection and response, continuous compliance evidence. The SIEM/SOC is tooling inside the boundary or a leveraged FedRAMP-authorized service. | `rollingstone-audit-service` (row 24), `rollingstone-compliance-service` (row 25), security team | FEDRAMP §10, §16, §19 |

These three concerns stay separate:
- Security audit events never travel through the operational log pipeline.
- The control tower never reads transactional databases directly.

## 4. Build order (WMS §24, FEDRAMP §22)

| Phase | Services (rows) |
|---|---|
| FEDRAMP §22 Q1–Q2 (alongside WMS 01–03) | Access (2), audit (24), compliance (25), API gateway (22) |
| WMS §24 01–03: SaaS foundation, facility and inventory model, inbound | Tenant (1), facility (3), master data (4), device (5), inbound (6), yard (7), inventory (8) |
| WMS §24 04–06: inventory control and replenishment, outbound orders, wave planning and allocation | Replenishment (9), inventory control (10), order (11), wave planning (12) |
| WMS §24 07–09: picking and packing, shipping and TMS, MHE/edge | Execution (13), shipping (15), transportation (16), returns (17), labor (18), equipment (19), edge (20), integration (21) |
| WMS §24 10–12: control tower, optimization, commercial SaaS maturity | Optimization (14), control tower (23), billing (26) |
| After their spec sections are approved (G1, G2, G19) | 3PL billing (27), VAS (28), chatbots (29), AI workforce (30) |

## Revision log

| Date | Change |
|---|---|
| 2026-12-09 | Created (DEV-08). Resolves G4 and G5. |

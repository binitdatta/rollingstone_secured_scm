#!/usr/bin/env bash
# Rollingstone commands against rollingstone-masterdata-service (Phase 3a §3.4). Every command names who acts:
#   infra/local/api/masterdata-api.sh TENANT USER COMMAND ...
# for example maintainer.tenant-a (master-data-maintainer: proposes) or approver.tenant-a (master-data-approver:
# approves, never their own change). Commands:
#   partners [TYPE]                          partner ID
#   create-partner ID TYPE NAME [SCHEME=VALUE ...]     TYPE: SUPPLIER STORE INVENTORY_OWNER CARRIER CUSTOMER_DESTINATION
#   set-identifiers ID [SCHEME=VALUE ...]    SCHEME: GLN DUNS SCAC EDI STORE_NUMBER OTHER   (always needs approval)
#   activate ID [REASON]                     deactivate ID [REASON]   (approval for suppliers, carriers, owners)
#   items [OWNER]                            item OWNER SKU           barcode CODE
#   create-item OWNER SKU DESCRIPTION BASE_UOM [UOM=UNITS ...]        e.g. CS=12 PL=480
#   add-gtin OWNER SKU UOM [GTIN]            without GTIN: a synthetic one (GS1 prefix 2, internal use)
#   set-tracking OWNER SKU LOT SERIAL [REASON]                        LOT and SERIAL: yes or no (needs approval)
#   set-conversions OWNER SKU [UOM=UNITS ...]                         (needs approval)
#   requests [STATUS]                        request ID               STATUS: PENDING (default) APPROVED REJECTED WITHDRAWN
#   approve ID [REASON]                      reject ID REASON         withdraw ID [REASON]
#
# Each command signs USER in to the tenant's realm in your browser (Authorization Code + PKCE S256 on rollingstone-web,
# redirect http://localhost:4200/callback), pre-filling the username. If the browser is still signed in as someone
# else, the sign-in form appears again. The access token stays in memory.
#
# Settings: ROLLINGSTONE_MASTERDATA_URL (default http://localhost:8098)
#           ROLLINGSTONE_KEYCLOAK_URL (default http://localhost:8080)
#
# Local development only (ADR-0001): synthetic data.
# Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4, §5; ADR-0006 §5; WMS §04, §19 "Request controls"
set -euo pipefail
exec python3 -I "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/masterdata_api.py" "$@"

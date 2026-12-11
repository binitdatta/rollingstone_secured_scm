#!/usr/bin/env bash
# Rollingstone commands against rollingstone-facility-service (Phase 3a §3.3):
#   infra/local/api/facility-api.sh TENANT warehouses
#   infra/local/api/facility-api.sh TENANT show WH
#   infra/local/api/facility-api.sh TENANT create-warehouse WH NAME TIMEZONE
#   infra/local/api/facility-api.sh TENANT add-building WH CODE NAME
#   infra/local/api/facility-api.sh TENANT add-zone WH CODE BUILDING TYPE NAME
#   infra/local/api/facility-api.sh TENANT location WH CODE
#   infra/local/api/facility-api.sh TENANT locations WH [ZONE]
#   infra/local/api/facility-api.sh TENANT add-location WH ZONE CODE
#   infra/local/api/facility-api.sh TENANT generate WH ZONE PATTERN AISLES BAYS LEVELS
#       PATTERN contains {aisle}, {bay} and {level}, optionally {zone}; each axis is FROM-TO, FROM-TO:WIDTH or A,B,C
#   infra/local/api/facility-api.sh TENANT block WH CODE REASON
#   infra/local/api/facility-api.sh TENANT unblock WH CODE REASON
#
# Each command signs you in to the tenant's realm in your browser, as access-api.sh does (Authorization Code + PKCE S256
# on rollingstone-web, redirect http://localhost:4200/callback). The access token stays in memory.
# What you see depends on your facility scope: outside it, a warehouse or location answers 404, as a missing one does.
#
# Settings: ROLLINGSTONE_FACILITY_URL (default http://localhost:8096)
#           ROLLINGSTONE_KEYCLOAK_URL (default http://localhost:8080)
#
# Local development only (ADR-0001): synthetic data.
# Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.3, §5; ADR-0006; WMS §04, §19 "Request controls"
set -euo pipefail
exec python3 -I "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/facility_api.py" "$@"

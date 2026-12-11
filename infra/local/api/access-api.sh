#!/usr/bin/env bash
# Rollingstone tenant administrator commands against rollingstone-access-service (Phase 3a §3.2):
#   infra/local/api/access-api.sh TENANT users [SEARCH]
#   infra/local/api/access-api.sh TENANT roles
#   infra/local/api/access-api.sh TENANT show USERNAME
#   infra/local/api/access-api.sh TENANT history USERNAME
#   infra/local/api/access-api.sh TENANT grant USERNAME ROLE
#   infra/local/api/access-api.sh TENANT revoke USERNAME ROLE
#   infra/local/api/access-api.sh TENANT scopes USERNAME SCOPE...   (SCOPE: ALL, WH1, WH1/Z1 or WH1/Z1/OWNER; or "none")
#   infra/local/api/access-api.sh TENANT disable USERNAME [--yes]
#
# Each command signs you in to the tenant's realm in your browser (Authorization Code + PKCE S256 on rollingstone-web,
# through its redirect http://localhost:4200/callback, which this script listens on until the portal of section 8
# takes that port). Sign in as the tenant administrator that provisioning created: the role is privileged, so Keycloak
# asks for your passkey (FEDRAMP §4 "Administration"). The access token stays in memory and is never printed or written.
# If the browser is still signed in to the realm as someone without tenant-administrator (for example a persona used
# with masterdata-api.sh), that Keycloak session is ended and the sign-in form appears again.
#
# Settings: ROLLINGSTONE_ACCESS_URL (default http://localhost:8094)
#           ROLLINGSTONE_KEYCLOAK_URL (default http://localhost:8080)
#
# Local development only (ADR-0001): synthetic data.
# Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2, §5; ADR-0006; WMS §15, §19 "Request controls"; FEDRAMP §4
set -euo pipefail
exec python3 -I "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/access_api.py" "$@"

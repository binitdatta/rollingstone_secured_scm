#!/usr/bin/env bash
# Rollingstone platform operator commands against rollingstone-tenant-service (DEV-12 point 2):
#   infra/local/api/tenant-api.sh provision TENANT_KEY "Display name"
#   infra/local/api/tenant-api.sh status TENANT_KEY
#   infra/local/api/tenant-api.sh suspend TENANT_KEY [--yes]
#
# Each command signs you in to the rollingstone-platform realm in your browser (Authorization Code + PKCE S256 through
# the loopback redirect http://127.0.0.1:4299/callback, RFC 8252), as a platform operator from
# infra/keycloak/.generated/platform-users.env. The first sign-in asks you to register a passkey (FEDRAMP §4
# "Administration"). The access token stays in memory and is never printed or written.
# "provision" prints the first tenant administrator's temporary password once; it is stored nowhere.
#
# Settings: ROLLINGSTONE_TENANT_URL (default http://localhost:8092)
#           ROLLINGSTONE_KEYCLOAK_URL (default http://localhost:8080)
#           ROLLINGSTONE_PLATFORM_CLI_PORT (default 4299; must match the client's redirect URI in the platform realm)
#
# Local development only (ADR-0001): synthetic data.
# Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 "Script"; DEV-12; FEDRAMP §4; WMS §19 "Request controls"
set -euo pipefail
exec python3 -I "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/tenant_api.py" "$@"

#!/usr/bin/env bash
# Prints an access token for a Rollingstone workload client, obtained with client credentials and private_key_jwt
# (DEV-04): a 60-second RS256 client assertion signed with the client's generated key, audience = token endpoint.
# Usage: infra/local/native/token.sh <tenant-key> <client-id>
#   e.g. infra/local/native/token.sh tenant-a rollingstone-wave-planning-service-client
# Settings: ROLLINGSTONE_KEYCLOAK_URL (default http://localhost:8080), ROLLINGSTONE_KEYS_DIR (default the generated keys).
#
# Local development helper only (ADR-0001; synthetic data): the assertion is signed by the openssl on PATH, which is
# not necessarily a FIPS-validated module. Services themselves only verify tokens, with BC-FIPS (DEV-01).
# Production: workloads sign with keys held in KMS (DEV-04).
#
# Implements: DEV-04, DEV-12; ADR-0001 §6
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: $0 <tenant-key> <client-id>" >&2; exit 2; }
TENANT="$1"
CLIENT="$2"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
KEYCLOAK_URL="${ROLLINGSTONE_KEYCLOAK_URL:-http://localhost:8080}"
KEYS_DIR="${ROLLINGSTONE_KEYS_DIR:-$ROOT/infra/local/.generated/keys}"
KEY="$KEYS_DIR/$TENANT/$CLIENT.pem"
[ -f "$KEY" ] || { echo "token: no key $KEY (run infra/local/native/setup.sh prepare)" >&2; exit 1; }

TOKEN_ENDPOINT="$KEYCLOAK_URL/realms/rollingstone-$TENANT/protocol/openid-connect/token"
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
now=$(date +%s)
header=$(printf '{"alg":"RS256","typ":"JWT","kid":"%s-%s-1"}' "$CLIENT" "$TENANT" | b64url)
payload=$(printf '{"iss":"%s","sub":"%s","aud":"%s","jti":"%s","iat":%d,"exp":%d}' \
  "$CLIENT" "$CLIENT" "$TOKEN_ENDPOINT" "$(openssl rand -hex 16)" "$now" "$((now + 60))" | b64url)
signature=$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -sign "$KEY" -binary | b64url)

response=$(curl -sS -X POST "$TOKEN_ENDPOINT" \
  --data-urlencode grant_type=client_credentials \
  --data-urlencode "client_id=$CLIENT" \
  --data-urlencode client_assertion_type=urn:ietf:params:oauth:client-assertion-type:jwt-bearer \
  --data-urlencode "client_assertion=$header.$payload.$signature")
printf '%s' "$response" | python3 -c '
import json, sys
body = json.load(sys.stdin)
if "access_token" not in body:
    sys.exit("token: " + body.get("error", "no token") + ": " + body.get("error_description", ""))
print(body["access_token"])'

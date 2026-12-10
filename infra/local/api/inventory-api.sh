#!/usr/bin/env bash
# Calls the Rollingstone inventory API with workload access tokens:
#   1. gets access tokens (client credentials + private_key_jwt) from the tenant's Keycloak realm
#   2. POST /v1/inventory/receipts      as rollingstone-inbound-service-client        (scope inventory.receive)
#   3. GET  /v1/inventory/availability  as rollingstone-wave-planning-service-client  (scope inventory.read)
#
# Usage: infra/local/api/inventory-api.sh [--tenant tenant-a] [--warehouse WH-1] [--sku SKU-DEMO] [--quantity 10]
# Settings: ROLLINGSTONE_INVENTORY_URL (default http://localhost:8090)
#           ROLLINGSTONE_KEYCLOAK_URL  (default http://localhost:8080; the Compose stack uses http://localhost:8180)
# Exits non-zero if a call does not return the expected status.
#
# Local development only (ADR-0001): synthetic data. Tokens are never printed; only their claims are.
# Implements: WMS §06, §19 "Request controls"; DEV-03, DEV-04, DEV-12; ADR-0001 §6
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
TOKEN_SH="$ROOT/infra/local/native/token.sh"
API="${ROLLINGSTONE_INVENTORY_URL:-http://localhost:8090}/v1/inventory"

TENANT="tenant-a"
WAREHOUSE="WH-1"
SKU="SKU-DEMO"
QUANTITY="10"

while [ $# -gt 0 ]; do
  case "$1" in
    --tenant) TENANT="$2"; shift 2 ;;
    --warehouse) WAREHOUSE="$2"; shift 2 ;;
    --sku) SKU="$2"; shift 2 ;;
    --quantity) QUANTITY="$2"; shift 2 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "unknown option: $1 (see --help)" >&2; exit 2 ;;
  esac
done

# Same rules as the API's request validation (WMS §19), checked here so the JSON below is always well formed.
[[ "$TENANT" =~ ^[a-z0-9-]{1,64}$ ]] || { echo "invalid --tenant" >&2; exit 2; }
[[ "$WAREHOUSE" =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || { echo "invalid --warehouse" >&2; exit 2; }
[[ "$SKU" =~ ^[A-Za-z0-9._:-]{1,64}$ ]] || { echo "invalid --sku" >&2; exit 2; }
[[ "$QUANTITY" =~ ^[1-9][0-9]{0,8}$ ]] || { echo "invalid --quantity (positive whole number)" >&2; exit 2; }

# Prints a token's identifying claims (never the token itself).
claims() {
  python3 -c '
import base64, json, sys, time
payload = sys.argv[1].split(".")[1]
c = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
print("   issuer=%s client=%s tenant=%s scope=%r expires in %ds" % (
    c.get("iss"), c.get("azp"), c.get("tenant"), c.get("scope"), c["exp"] - int(time.time())))' "$1"
}

# call METHOD URL TOKEN EXPECTED_STATUS [BODY] [HEADER...]: prints the status and the pretty-printed body.
call() {
  local method="$1" url="$2" token="$3" expected="$4" body="${5:-}"
  shift 4; [ $# -gt 0 ] && shift
  local args=(-sS -X "$method" "$url" -H "Authorization: Bearer $token" -H "Accept: application/json" -w $'\n%{http_code}')
  [ -n "$body" ] && args+=(-H "Content-Type: application/json" --data "$body")
  for header in "$@"; do args+=(-H "$header"); done
  local response status
  response=$(curl "${args[@]}")
  status="${response##*$'\n'}"
  echo "   HTTP $status"
  printf '%s' "${response%$'\n'*}" | python3 -m json.tool 2>/dev/null | sed 's/^/   /' || printf '   %s\n' "${response%$'\n'*}"
  if [ "$status" != "$expected" ]; then
    echo "   expected HTTP $expected" >&2
    return 1
  fi
}

echo "1. Access tokens from realm rollingstone-$TENANT (private_key_jwt)"
INBOUND_TOKEN=$("$TOKEN_SH" "$TENANT" rollingstone-inbound-service-client)
claims "$INBOUND_TOKEN"
READER_TOKEN=$("$TOKEN_SH" "$TENANT" rollingstone-wave-planning-service-client)
claims "$READER_TOKEN"

IDEMPOTENCY_KEY="demo-receipt-$(date +%s)-$RANDOM"
echo
echo "2. POST $API/receipts  (receive $QUANTITY x $SKU into $WAREHOUSE; Idempotency-Key $IDEMPOTENCY_KEY)"
call POST "$API/receipts" "$INBOUND_TOKEN" 201 \
  "{\"warehouseId\":\"$WAREHOUSE\",\"ownerId\":\"OWNER-1\",\"sku\":\"$SKU\",\"locationId\":\"A-01-01\",\"disposition\":\"AVAILABLE\",\"uom\":\"EA\",\"quantity\":$QUANTITY,\"reference\":\"ASN-DEMO\"}" \
  "Idempotency-Key: $IDEMPOTENCY_KEY"

echo
echo "3. GET $API/availability?warehouseId=$WAREHOUSE&sku=$SKU"
call GET "$API/availability?warehouseId=$WAREHOUSE&sku=$SKU" "$READER_TOKEN" 200

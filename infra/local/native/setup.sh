#!/usr/bin/env bash
# Rollingstone on a developer's own MySQL 8, standalone Keycloak 26 and RabbitMQ 4, without Docker: an alternative to the
# Docker Compose stack (infra/local/compose.yaml), which stays the reference local stack (ADR-0001 §6).
# Integration tests are unaffected: they still use Testcontainers with the digest-pinned images.
#
# Steps (default: all, in this order):
#   prepare   generate passwords, workload keys and rendered realms (bootstrap.sh; git-ignored files only)
#   mysql     create the rollingstone_inventory schema and its two least-privilege users (asks for the admin password)
#   keycloak  import the rollingstone-tenant-a and rollingstone-tenant-b realms with kcadm.sh (asks for the admin password)
#   rabbitmq  import the broker topology, users and permissions with rabbitmqctl (infra/rabbitmq; ADR-0005)
#   env       write infra/local/.env.native for running the service with the "local" profile
#   check     connect as the runtime user over TLS, fetch a workload token from each realm, list the broker permissions
#
# Settings (environment variables, with defaults):
#   ROLLINGSTONE_MYSQL_HOST=127.0.0.1  ROLLINGSTONE_MYSQL_PORT=3306  ROLLINGSTONE_MYSQL_ADMIN=root
#   ROLLINGSTONE_MYSQL_CLIENT=mysql on PATH, else /usr/local/mysql/bin/mysql
#   ROLLINGSTONE_KEYCLOAK_URL=http://localhost:8080  ROLLINGSTONE_KEYCLOAK_ADMIN=admin
#   KEYCLOAK_HOME=directory of the Keycloak distribution (required for the keycloak step)
#   ROLLINGSTONE_REPLACE_REALMS=1 deletes and re-imports existing rollingstone-tenant-* realms
#   ROLLINGSTONE_REALM_RSA_KEY_SIZE=4096 for Keycloak releases that reject the template's RSA 3072 realm key (26.2.x
#     answers HTTP 500); only 4096 is accepted here, so the key never drops below the template's strength
#   ROLLINGSTONE_INVENTORY_PORT=8090  ROLLINGSTONE_INVENTORY_MANAGEMENT_PORT=8091 (8080 is Keycloak's)
#   ROLLINGSTONE_RABBITMQ_HOST=localhost  ROLLINGSTONE_RABBITMQ_PORT=5672
#   ROLLINGSTONE_RABBITMQCTL=rabbitmqctl on PATH, else /usr/local/sbin/rabbitmqctl (Homebrew on Intel Macs)
#
# Admin passwords are typed at the prompts of the mysql client and kcadm.sh, or taken from
# ROLLINGSTONE_MYSQL_ADMIN_PASSWORD and ROLLINGSTONE_KEYCLOAK_ADMIN_PASSWORD if set (for non-interactive use). They are
# never written to a file. POC (ADR-0001): synthetic data and locally generated secrets only. Production: managed database and
# Keycloak per DEV-03 and DEV-07, secrets from a secret manager with workload identity (FEDRAMP §9).
#
# Implements: ADR-0001 §6; docs/plan/PHASE-2-FOUNDATION.md §4.1; DEV-02 control 4, DEV-03, DEV-04, DEV-12, DEV-13; ADR-0005;
# FEDRAMP §9
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
LOCAL="$ROOT/infra/local"
GEN="$LOCAL/.generated"
KC_GEN="$ROOT/infra/keycloak/.generated"
TENANTS="tenant-a tenant-b"

MYSQL_HOST="${ROLLINGSTONE_MYSQL_HOST:-127.0.0.1}"
MYSQL_PORT="${ROLLINGSTONE_MYSQL_PORT:-3306}"
MYSQL_ADMIN="${ROLLINGSTONE_MYSQL_ADMIN:-root}"
MYSQL_CLIENT="${ROLLINGSTONE_MYSQL_CLIENT:-$(command -v mysql || echo /usr/local/mysql/bin/mysql)}"
KEYCLOAK_URL="${ROLLINGSTONE_KEYCLOAK_URL:-http://localhost:8080}"
KEYCLOAK_ADMIN="${ROLLINGSTONE_KEYCLOAK_ADMIN:-admin}"
SERVICE_PORT="${ROLLINGSTONE_INVENTORY_PORT:-8090}"
MANAGEMENT_PORT="${ROLLINGSTONE_INVENTORY_MANAGEMENT_PORT:-8091}"
RABBITMQ_HOST="${ROLLINGSTONE_RABBITMQ_HOST:-localhost}"
RABBITMQ_PORT="${ROLLINGSTONE_RABBITMQ_PORT:-5672}"
RABBITMQCTL="${ROLLINGSTONE_RABBITMQCTL:-$(command -v rabbitmqctl || echo /usr/local/sbin/rabbitmqctl)}"

die() { echo "native setup: $*" >&2; exit 1; }
generated() { grep "^$2=" "$1" | head -1 | cut -d= -f2-; }

prepare() {
  ROLLINGSTONE_NATIVE=1 "$LOCAL/bootstrap.sh" >/dev/null
  echo "prepare: secrets, workload keys and realms are in $GEN and $KC_GEN (git-ignored)"
}

mysql_step() {
  [ -x "$MYSQL_CLIENT" ] || die "mysql client not found; set ROLLINGSTONE_MYSQL_CLIENT"
  [ -f "$GEN/mysql.env" ] || die "run the prepare step first"
  local app migrator
  app=$(generated "$GEN/mysql.env" INVENTORY_APP_PASSWORD)
  migrator=$(generated "$GEN/mysql.env" INVENTORY_MIGRATOR_PASSWORD)
  echo "mysql: connecting to $MYSQL_HOST:$MYSQL_PORT as $MYSQL_ADMIN over TLS"
  # The shared template without the Keycloak schema (a standalone Keycloak keeps its own database), plus ALTER USER
  # so that re-running after regenerating the passwords keeps the users in step with .env.native.
  {
    sed -e '/[Kk]eycloak/d' \
        -e "s/@@INVENTORY_APP_PASSWORD@@/$app/" \
        -e "s/@@INVENTORY_MIGRATOR_PASSWORD@@/$migrator/" \
        "$LOCAL/mysql/rollingstone-users.sql.tmpl"
    echo "ALTER USER 'rs_inventory_app'@'%' IDENTIFIED BY '$app' REQUIRE SSL;"
    echo "ALTER USER 'rs_inventory_migrator'@'%' IDENTIFIED BY '$migrator' REQUIRE SSL;"
  } | if [ -n "${ROLLINGSTONE_MYSQL_ADMIN_PASSWORD:-}" ]; then
        MYSQL_PWD="$ROLLINGSTONE_MYSQL_ADMIN_PASSWORD" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_ADMIN" \
          --ssl-mode=REQUIRED
      else
        "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_ADMIN" -p --ssl-mode=REQUIRED
      fi
  echo "mysql: schema rollingstone_inventory, users rs_inventory_app (DML) and rs_inventory_migrator (DDL) are ready"
}

keycloak_step() {
  [ -n "${KEYCLOAK_HOME:-}" ] || die "set KEYCLOAK_HOME to your Keycloak directory (the one containing bin/kcadm.sh)"
  local kcadm="$KEYCLOAK_HOME/bin/kcadm.sh"
  [ -x "$kcadm" ] || die "$kcadm not found"
  [ -d "$KC_GEN/realms" ] || die "run the prepare step first"
  # kcadm keeps its admin session in this file: git-ignored, private, and deleted when the step ends.
  local config="$GEN/kcadm-session.json"
  trap 'rm -f "$config"' RETURN
  echo "keycloak: logging in to $KEYCLOAK_URL realm master as $KEYCLOAK_ADMIN"
  local login=(config credentials --config "$config" --server "$KEYCLOAK_URL" --realm master --user "$KEYCLOAK_ADMIN")
  if [ -n "${ROLLINGSTONE_KEYCLOAK_ADMIN_PASSWORD:-}" ]; then
    login+=(--password "$ROLLINGSTONE_KEYCLOAK_ADMIN_PASSWORD")
  fi
  "$kcadm" "${login[@]}"
  for tenant in $TENANTS; do
    local realm="rollingstone-$tenant"
    if "$kcadm" get "realms/$realm" --config "$config" --fields realm >/dev/null 2>&1; then
      if [ "${ROLLINGSTONE_REPLACE_REALMS:-0}" = "1" ]; then
        "$kcadm" delete "realms/$realm" --config "$config"
        echo "keycloak: deleted $realm"
      else
        echo "keycloak: $realm already exists; kept (ROLLINGSTONE_REPLACE_REALMS=1 re-imports it from the template)"
        continue
      fi
    fi
    local file="$KC_GEN/realms/$realm.json"
    if [ -n "${ROLLINGSTONE_REALM_RSA_KEY_SIZE:-}" ]; then
      [ "$ROLLINGSTONE_REALM_RSA_KEY_SIZE" = "4096" ] || die "ROLLINGSTONE_REALM_RSA_KEY_SIZE may only be 4096"
      file="$KC_GEN/realms/$realm.rsa4096.json"
      python3 - "$KC_GEN/realms/$realm.json" "$file" <<'PY'
import json, sys
realm = json.load(open(sys.argv[1]))
for key in realm["components"]["org.keycloak.keys.KeyProvider"]:
    if key["providerId"] == "rsa-generated":
        key["config"]["keySize"] = ["4096"]
json.dump(realm, open(sys.argv[2], "w"), indent=2)
PY
      echo "keycloak: $realm uses an RSA 4096 realm key (template: 3072) for this Keycloak release"
    fi
    "$kcadm" create realms --config "$config" -f "$file"
    echo "keycloak: imported $realm from the realm template"
  done
}

# The bounded contexts with an event stream and a service user in infra/rabbitmq/definitions.json.tmpl.
RABBITMQ_CONTEXTS="inventory tenant access facility masterdata"

# True once the asynchronous import has created the audit archive, every context's stream and every service user's
# permissions.
rabbitmq_imported() {
  local queues context
  "$RABBITMQCTL" list_queues -p rollingstone-audit name --silent 2>/dev/null | grep -qx rollingstone.audit.archive \
    || return 1
  queues=$("$RABBITMQCTL" list_queues -p rollingstone name --silent 2>/dev/null) || return 1
  for context in $RABBITMQ_CONTEXTS; do
    echo "$queues" | grep -qx "rollingstone.$context.events.stream" || return 1
    "$RABBITMQCTL" list_user_permissions "rollingstone-$context-service" --silent 2>/dev/null \
      | grep -q '^rollingstone[[:space:]]' || return 1
  done
}

rabbitmq_step() {
  [ -x "$RABBITMQCTL" ] || die "rabbitmqctl not found; set ROLLINGSTONE_RABBITMQCTL"
  [ -f "$GEN/rabbitmq/definitions.json" ] || die "run the prepare step first"
  # Importing merges: existing vhosts, users and queues are kept, and the Rollingstone users get the generated
  # passwords. Run it again after the prepare step regenerates them.
  echo "rabbitmq: importing infra/rabbitmq topology into the broker managed by $RABBITMQCTL"
  "$RABBITMQCTL" import_definitions "$GEN/rabbitmq/definitions.json"
  # The import runs asynchronously in the broker: wait until the topology and permissions are really there.
  local tries=0
  until rabbitmq_imported; do
    tries=$((tries + 1))
    [ "$tries" -le 30 ] || die "the import did not complete within 30 seconds; check the RabbitMQ log"
    sleep 1
  done
  echo "rabbitmq: verified: vhosts rollingstone and rollingstone-audit, the audit archive, and for each of"
  echo "          $RABBITMQ_CONTEXTS: its event stream and its service user (write to its own exchanges only)"
  if "$RABBITMQCTL" list_users --silent 2>/dev/null | awk '{print $1}' | grep -qx guest; then
    echo "rabbitmq: note: your broker still has the 'guest' user. RabbitMQ allows it from localhost only; Rollingstone"
    echo "          never uses it. Delete it with: $RABBITMQCTL delete_user guest"
  fi
}

env_step() {
  [ -f "$GEN/mysql.env" ] || die "run the prepare step first"
  umask 077
  cat > "$LOCAL/.env.native" <<ENV
# Generated by infra/local/native/setup.sh. Local only; never commit (matched by .env.* in .gitignore).
# Use: set -a; . infra/local/.env.native; set +a
ROLLINGSTONE_INVENTORY_DB_URL='jdbc:mysql://$MYSQL_HOST:$MYSQL_PORT/rollingstone_inventory?sslMode=REQUIRED&tlsVersions=TLSv1.3,TLSv1.2'
ROLLINGSTONE_INVENTORY_DB_USERNAME='rs_inventory_app'
ROLLINGSTONE_INVENTORY_DB_PASSWORD='$(generated "$GEN/mysql.env" INVENTORY_APP_PASSWORD)'
ROLLINGSTONE_INVENTORY_MIGRATION_USERNAME='rs_inventory_migrator'
ROLLINGSTONE_INVENTORY_MIGRATION_PASSWORD='$(generated "$GEN/mysql.env" INVENTORY_MIGRATOR_PASSWORD)'
ROLLINGSTONE_KEYCLOAK_URL='$KEYCLOAK_URL'
ROLLINGSTONE_KEYS_DIR='$GEN/keys'
ROLLINGSTONE_INVENTORY_PORT='$SERVICE_PORT'
ROLLINGSTONE_INVENTORY_MANAGEMENT_PORT='$MANAGEMENT_PORT'
ROLLINGSTONE_RABBITMQ_HOST='$RABBITMQ_HOST'
ROLLINGSTONE_RABBITMQ_PORT='$RABBITMQ_PORT'
ROLLINGSTONE_RABBITMQ_USERNAME='rollingstone-inventory-service'
ROLLINGSTONE_RABBITMQ_PASSWORD='$(generated "$GEN/rabbitmq.env" RABBITMQ_INVENTORY_PASSWORD)'
SPRING_PROFILES_ACTIVE='local'
ENV
  # The same settings as a properties file, imported by the service's "local" profile when it starts from the
  # repository root (the shared IntelliJ run configuration in .run/ does), so no environment variables are needed.
  sed -n "s/^\([A-Z_]*\)='\(.*\)'$/\1=\2/p" "$LOCAL/.env.native" | grep -v '^SPRING_PROFILES_ACTIVE=' \
    > "$GEN/rollingstone-inventory-service.properties"
  echo "env: wrote $LOCAL/.env.native and $GEN/rollingstone-inventory-service.properties"
  echo "     (service on :$SERVICE_PORT, actuator on :$MANAGEMENT_PORT)"
}

check_step() {
  [ -f "$GEN/mysql.env" ] || die "run the prepare step first"
  echo "check: runtime user over TLS"
  MYSQL_PWD="$(generated "$GEN/mysql.env" INVENTORY_APP_PASSWORD)" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" \
    -u rs_inventory_app --ssl-mode=REQUIRED -N -e \
    "SELECT CURRENT_USER(), @@version, (SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME='Ssl_version');"
  for tenant in $TENANTS; do
    if ROLLINGSTONE_KEYCLOAK_URL="$KEYCLOAK_URL" "$LOCAL/native/token.sh" "$tenant" \
        rollingstone-wave-planning-service-client >/dev/null; then
      echo "check: private_key_jwt token from rollingstone-$tenant: ok"
    else
      echo "check: private_key_jwt token from rollingstone-$tenant: FAILED" >&2
      return 1
    fi
  done
  if [ -x "$RABBITMQCTL" ]; then
    local context
    for context in $RABBITMQ_CONTEXTS; do
      echo "check: broker permissions of rollingstone-$context-service (vhost, configure, write, read)"
      "$RABBITMQCTL" list_user_permissions "rollingstone-$context-service" --silent
    done
  fi
}

case "${1:-all}" in
  prepare) prepare ;;
  mysql) mysql_step ;;
  keycloak) keycloak_step ;;
  rabbitmq) rabbitmq_step ;;
  env) env_step ;;
  check) check_step ;;
  all) prepare; mysql_step; keycloak_step; rabbitmq_step; env_step; check_step ;;
  *) die "unknown step '$1' (prepare | mysql | keycloak | rabbitmq | env | check | all)" ;;
esac

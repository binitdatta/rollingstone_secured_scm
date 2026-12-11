#!/usr/bin/env bash
# Rollingstone on a developer's own MySQL 8, standalone Keycloak 26 and RabbitMQ 4, without Docker: an alternative to the
# Docker Compose stack (infra/local/compose.yaml), which stays the reference local stack (ADR-0001 §6).
# Integration tests are unaffected: they still use Testcontainers with the digest-pinned images.
#
# Steps (default: all, in this order):
#   prepare   generate passwords, workload keys and rendered realms (bootstrap.sh; git-ignored files only)
#   mysql     create the rollingstone_inventory, rollingstone_tenant, rollingstone_access, rollingstone_facility and
#             rollingstone_masterdata schemas, each with two least-privilege users
#             (asks for the admin password)
#   platform  import the tenant-less rollingstone-platform realm, and create the rollingstone-tenant-provisioner client in
#             the master realm: private_key_jwt through the tenant service's JWKS URL, realm role create-realm only
#             (DEV-12; asks for the admin password). Nothing else in master is changed.
#   rabbitmq  import the broker topology, users and permissions with rabbitmqctl (infra/rabbitmq; ADR-0005)
#   env       write infra/local/.env.native and the properties files the services' "local" profile reads
#   keycloak  after tenant-a and tenant-b are provisioned (infra/local/api/tenant-api.sh): install the stand-in workload
#             clients of services that do not exist yet (inbound, wave planning) from the rendered realm template
#             (DEV-12: automation from the template, never by hand), and the synthetic personas controller,
#             supervisor, picker, maintainer and approver (passwords in infra/keycloak/.generated/<tenant>-users.env).
#             An existing persona's password is reset to the file's and any lockout cleared; then every persona's
#             sign-in is checked (signin_check.py), and the step fails if one does not sign in. Realms are never
#             imported any more: a tenant realm is created only by rollingstone-tenant-service (Phase 3a §2.2, §5).
#   check     connect as the runtime users over TLS, fetch a workload token from each realm, list the broker permissions
#
# "all" runs prepare, mysql, platform, rabbitmq and env. Then start rollingstone-tenant-service, provision the tenants,
# and run the keycloak and check steps (README "Local runbook").
#
# Settings (environment variables, with defaults):
#   ROLLINGSTONE_MYSQL_HOST=127.0.0.1  ROLLINGSTONE_MYSQL_PORT=3306  ROLLINGSTONE_MYSQL_ADMIN=root
#   ROLLINGSTONE_MYSQL_CLIENT=mysql on PATH, else /usr/local/mysql/bin/mysql
#   ROLLINGSTONE_KEYCLOAK_URL=http://localhost:8080  ROLLINGSTONE_KEYCLOAK_ADMIN=admin
#   KEYCLOAK_HOME=directory of the Keycloak distribution (required for the keycloak step)
#   ROLLINGSTONE_REPLACE_REALMS=1 re-imports the rollingstone-platform realm (platform step), and deletes
#     rollingstone-tenant-a and rollingstone-tenant-b if they were imported by an earlier version of this script rather
#     than provisioned (keycloak step), so the tenant service can provision them
#   ROLLINGSTONE_REALM_RSA_KEY_SIZE=4096 for Keycloak releases that reject the template's RSA 3072 realm key (26.2.x
#     answers HTTP 500); only 4096 is accepted, so the key never drops below the template's strength. The env step
#     passes it to the tenant service, which applies it to every realm it provisions.
#   ROLLINGSTONE_INVENTORY_PORT=8090  ROLLINGSTONE_INVENTORY_MANAGEMENT_PORT=8091 (8080 is Keycloak's)
#   ROLLINGSTONE_TENANT_PORT=8092  ROLLINGSTONE_TENANT_MANAGEMENT_PORT=8093 (the management port serves /actuator/jwks)
#   ROLLINGSTONE_ACCESS_PORT=8094  ROLLINGSTONE_ACCESS_MANAGEMENT_PORT=8095
#   ROLLINGSTONE_FACILITY_PORT=8096  ROLLINGSTONE_FACILITY_MANAGEMENT_PORT=8097
#   ROLLINGSTONE_MASTERDATA_PORT=8098  ROLLINGSTONE_MASTERDATA_MANAGEMENT_PORT=8099
#   ROLLINGSTONE_RABBITMQ_HOST=localhost  ROLLINGSTONE_RABBITMQ_PORT=5672
#   ROLLINGSTONE_RABBITMQCTL=rabbitmqctl on PATH, else /usr/local/sbin/rabbitmqctl (Homebrew on Intel Macs)
#
# Admin passwords are typed at the prompts of the mysql client and kcadm.sh, or taken from
# ROLLINGSTONE_MYSQL_ADMIN_PASSWORD and ROLLINGSTONE_KEYCLOAK_ADMIN_PASSWORD if set (for non-interactive use). They are
# never written to a file. POC (ADR-0001): synthetic data and locally generated secrets only. Production: managed database and
# Keycloak per DEV-03 and DEV-07, secrets from a secret manager with workload identity (FEDRAMP §9).
#
# Implements: ADR-0001 §6; docs/plan/PHASE-2-FOUNDATION.md §4.1; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4, §5; DEV-02
# control 4, DEV-03, DEV-04, DEV-12, DEV-13; ADR-0005; FEDRAMP §9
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
TENANT_PORT="${ROLLINGSTONE_TENANT_PORT:-8092}"
TENANT_MANAGEMENT_PORT="${ROLLINGSTONE_TENANT_MANAGEMENT_PORT:-8093}"
ACCESS_PORT="${ROLLINGSTONE_ACCESS_PORT:-8094}"
ACCESS_MANAGEMENT_PORT="${ROLLINGSTONE_ACCESS_MANAGEMENT_PORT:-8095}"
FACILITY_PORT="${ROLLINGSTONE_FACILITY_PORT:-8096}"
FACILITY_MANAGEMENT_PORT="${ROLLINGSTONE_FACILITY_MANAGEMENT_PORT:-8097}"
MASTERDATA_PORT="${ROLLINGSTONE_MASTERDATA_PORT:-8098}"
MASTERDATA_MANAGEMENT_PORT="${ROLLINGSTONE_MASTERDATA_MANAGEMENT_PORT:-8099}"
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
  local app migrator tenant_app tenant_migrator access_app access_migrator facility_app facility_migrator
  local masterdata_app masterdata_migrator
  app=$(generated "$GEN/mysql.env" INVENTORY_APP_PASSWORD)
  migrator=$(generated "$GEN/mysql.env" INVENTORY_MIGRATOR_PASSWORD)
  tenant_app=$(generated "$GEN/mysql.env" TENANT_APP_PASSWORD)
  tenant_migrator=$(generated "$GEN/mysql.env" TENANT_MIGRATOR_PASSWORD)
  access_app=$(generated "$GEN/mysql.env" ACCESS_APP_PASSWORD)
  access_migrator=$(generated "$GEN/mysql.env" ACCESS_MIGRATOR_PASSWORD)
  facility_app=$(generated "$GEN/mysql.env" FACILITY_APP_PASSWORD)
  facility_migrator=$(generated "$GEN/mysql.env" FACILITY_MIGRATOR_PASSWORD)
  masterdata_app=$(generated "$GEN/mysql.env" MASTERDATA_APP_PASSWORD)
  masterdata_migrator=$(generated "$GEN/mysql.env" MASTERDATA_MIGRATOR_PASSWORD)
  [ -n "$tenant_app" ] && [ -n "$tenant_migrator" ] && [ -n "$access_app" ] && [ -n "$access_migrator" ] \
    && [ -n "$facility_app" ] && [ -n "$facility_migrator" ] && [ -n "$masterdata_app" ] && [ -n "$masterdata_migrator" ] \
    || die "run the prepare step again: it adds the newer services' passwords"
  echo "mysql: connecting to $MYSQL_HOST:$MYSQL_PORT as $MYSQL_ADMIN over TLS"
  # The shared template without the Keycloak schema (a standalone Keycloak keeps its own database), plus ALTER USER
  # so that re-running after regenerating the passwords keeps the users in step with .env.native.
  {
    sed -e '/[Kk]eycloak/d' \
        -e "s/@@INVENTORY_APP_PASSWORD@@/$app/" \
        -e "s/@@INVENTORY_MIGRATOR_PASSWORD@@/$migrator/" \
        -e "s/@@TENANT_APP_PASSWORD@@/$tenant_app/" \
        -e "s/@@TENANT_MIGRATOR_PASSWORD@@/$tenant_migrator/" \
        -e "s/@@ACCESS_APP_PASSWORD@@/$access_app/" \
        -e "s/@@ACCESS_MIGRATOR_PASSWORD@@/$access_migrator/" \
        -e "s/@@FACILITY_APP_PASSWORD@@/$facility_app/" \
        -e "s/@@FACILITY_MIGRATOR_PASSWORD@@/$facility_migrator/" \
        -e "s/@@MASTERDATA_APP_PASSWORD@@/$masterdata_app/" \
        -e "s/@@MASTERDATA_MIGRATOR_PASSWORD@@/$masterdata_migrator/" \
        "$LOCAL/mysql/rollingstone-users.sql.tmpl"
    echo "ALTER USER 'rs_inventory_app'@'%' IDENTIFIED BY '$app' REQUIRE SSL;"
    echo "ALTER USER 'rs_inventory_migrator'@'%' IDENTIFIED BY '$migrator' REQUIRE SSL;"
    echo "ALTER USER 'rs_tenant_app'@'%' IDENTIFIED BY '$tenant_app' REQUIRE SSL;"
    echo "ALTER USER 'rs_tenant_migrator'@'%' IDENTIFIED BY '$tenant_migrator' REQUIRE SSL;"
    echo "ALTER USER 'rs_access_app'@'%' IDENTIFIED BY '$access_app' REQUIRE SSL;"
    echo "ALTER USER 'rs_access_migrator'@'%' IDENTIFIED BY '$access_migrator' REQUIRE SSL;"
    echo "ALTER USER 'rs_facility_app'@'%' IDENTIFIED BY '$facility_app' REQUIRE SSL;"
    echo "ALTER USER 'rs_facility_migrator'@'%' IDENTIFIED BY '$facility_migrator' REQUIRE SSL;"
    echo "ALTER USER 'rs_masterdata_app'@'%' IDENTIFIED BY '$masterdata_app' REQUIRE SSL;"
    echo "ALTER USER 'rs_masterdata_migrator'@'%' IDENTIFIED BY '$masterdata_migrator' REQUIRE SSL;"
  } | if [ -n "${ROLLINGSTONE_MYSQL_ADMIN_PASSWORD:-}" ]; then
        MYSQL_PWD="$ROLLINGSTONE_MYSQL_ADMIN_PASSWORD" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_ADMIN" \
          --ssl-mode=REQUIRED
      else
        "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_ADMIN" -p --ssl-mode=REQUIRED
      fi
  echo "mysql: schema rollingstone_inventory, users rs_inventory_app (DML) and rs_inventory_migrator (DDL) are ready"
  echo "mysql: schema rollingstone_tenant, users rs_tenant_app (DML) and rs_tenant_migrator (DDL) are ready"
  echo "mysql: schema rollingstone_access, users rs_access_app (DML) and rs_access_migrator (DDL) are ready"
  echo "mysql: schema rollingstone_facility, users rs_facility_app (DML) and rs_facility_migrator (DDL) are ready"
  echo "mysql: schema rollingstone_masterdata, users rs_masterdata_app (DML) and rs_masterdata_migrator (DDL) are ready"
}

kcadm_login() {
  [ -n "${KEYCLOAK_HOME:-}" ] || die "set KEYCLOAK_HOME to your Keycloak directory (the one containing bin/kcadm.sh)"
  KCADM="$KEYCLOAK_HOME/bin/kcadm.sh"
  [ -x "$KCADM" ] || die "$KCADM not found"
  [ -d "$KC_GEN/realms" ] || die "run the prepare step first"
  echo "keycloak: logging in to $KEYCLOAK_URL realm master as $KEYCLOAK_ADMIN"
  local login=(config credentials --config "$KCADM_CONFIG" --server "$KEYCLOAK_URL" --realm master --user "$KEYCLOAK_ADMIN")
  if [ -n "${ROLLINGSTONE_KEYCLOAK_ADMIN_PASSWORD:-}" ]; then
    login+=(--password "$ROLLINGSTONE_KEYCLOAK_ADMIN_PASSWORD")
  fi
  "$KCADM" "${login[@]}"
}

# Prints the realm file to import: the rendered one, or a copy with an RSA 4096 realm key for Keycloak releases that
# reject the template's 3072 (ROLLINGSTONE_REALM_RSA_KEY_SIZE=4096; never weaker than the template).
realm_file() {
  local realm="$1" file="$KC_GEN/realms/$1.json"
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
    echo "keycloak: $realm uses an RSA 4096 realm key (template: 3072) for this Keycloak release" >&2
  fi
  echo "$file"
}

import_realm() {
  local realm="$1"
  if "$KCADM" get "realms/$realm" --config "$KCADM_CONFIG" --fields realm >/dev/null 2>&1; then
    if [ "${ROLLINGSTONE_REPLACE_REALMS:-0}" = "1" ]; then
      "$KCADM" delete "realms/$realm" --config "$KCADM_CONFIG"
      echo "keycloak: deleted $realm"
    else
      echo "keycloak: $realm already exists; kept (ROLLINGSTONE_REPLACE_REALMS=1 re-imports it from the template)"
      return 0
    fi
  fi
  "$KCADM" create realms --config "$KCADM_CONFIG" -f "$(realm_file "$realm")"
  echo "keycloak: imported $realm from its template"
}

# The stand-in workload clients (bootstrap.sh WORKLOADS) of services that do not exist yet, copied from the rendered
# realm of each tenant into its provisioned realm: the same template, the same keys (DEV-12). Clients the template
# defines for real services, such as rollingstone-tenant-service-client, were created by provisioning itself.
STAND_IN_CLIENTS="rollingstone-inbound-service-client rollingstone-wave-planning-service-client"
# Synthetic, non-privileged people for the tenant administrator to manage (Phase 3a §3.2), and the master-data maker
# and checker (ADR-0006 §5). The tenant administrator comes from provisioning; lockout.<tenant> stays a test-only persona.
export PERSONAS="controller supervisor picker maintainer approver"

keycloak_step() {
  # kcadm keeps its admin session in this file: git-ignored, private, and deleted when the step ends.
  KCADM_CONFIG="$GEN/kcadm-session.json"
  trap 'rm -f "$KCADM_CONFIG"; rm -rf "$GEN/stand-in-clients"' RETURN
  kcadm_login
  local tenant realm attributes client id result failed=""
  for tenant in $TENANTS; do
    realm="rollingstone-$tenant"
    # The whole representation: kcadm's "--fields attributes" returns an empty map.
    if ! attributes=$("$KCADM" get "realms/$realm" --config "$KCADM_CONFIG" 2>/dev/null); then
      echo "keycloak: $realm does not exist yet; provision it first: infra/local/api/tenant-api.sh provision $tenant" >&2
      return 1
    fi
    if ! python3 -I -c 'import json, sys; sys.exit(0 if (json.load(sys.stdin).get("attributes") or {}).get("rollingstone.provisioning-run") else 1)' \
        <<< "$attributes"; then
      # Imported by an earlier version of this script: the tenant service never adopts a realm it did not create.
      if [ "${ROLLINGSTONE_REPLACE_REALMS:-0}" = "1" ]; then
        "$KCADM" delete "realms/$realm" --config "$KCADM_CONFIG"
        echo "keycloak: deleted $realm (imported, not provisioned); now run: infra/local/api/tenant-api.sh provision $tenant"
        continue
      fi
      echo "keycloak: $realm was imported, not provisioned, so no service trusts it. ROLLINGSTONE_REPLACE_REALMS=1 deletes" >&2
      echo "          it; then provision it with infra/local/api/tenant-api.sh provision $tenant" >&2
      return 1
    fi
    mkdir -p "$GEN/stand-in-clients"
    python3 -I - "$KC_GEN/realms/$realm.json" "$GEN/stand-in-clients" "$tenant" $STAND_IN_CLIENTS <<'PY'
import json, os, sys
realm, out, tenant, wanted = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4:]
rendered = json.load(open(realm))
clients = {c["clientId"]: c for c in rendered["clients"]}
for client_id in wanted:
    json.dump(clients[client_id], open(f"{out}/{client_id}.json", "w"))
for user in rendered.get("users", []):
    if user["username"] in [f"{p}.{tenant}" for p in os.environ["PERSONAS"].split()]:
        json.dump(user, open(f"{out}/{user['username']}.json", "w"))
PY
    for client in $STAND_IN_CLIENTS; do
      id=$("$KCADM" get clients -r "$realm" --config "$KCADM_CONFIG" -q clientId="$client" --fields id --format csv \
        --noquotes)
      if [ -n "$id" ]; then
        "$KCADM" update "clients/$id" -r "$realm" --config "$KCADM_CONFIG" -f "$GEN/stand-in-clients/$client.json"
        echo "keycloak: updated $client in $realm from the template"
      else
        "$KCADM" create clients -r "$realm" --config "$KCADM_CONFIG" -f "$GEN/stand-in-clients/$client.json"
        echo "keycloak: created $client in $realm from the template"
      fi
    done
    for persona in $PERSONAS; do
      id=$("$KCADM" get users -r "$realm" --config "$KCADM_CONFIG" -q exact=true -q username="$persona.$tenant" \
        --fields id --format csv --noquotes)
      if [ -n "$id" ]; then
        # The users file is the truth for synthetic passwords: set it again and clear any sign-in lockout. Whether the
        # user is enabled (the access service may have disabled them) is left as it is.
        python3 -I -c 'import json, sys; print(json.dumps(json.load(open(sys.argv[1]))["credentials"][0]))' \
          "$GEN/stand-in-clients/$persona.$tenant.json" \
          | "$KCADM" update "users/$id/reset-password" -r "$realm" --config "$KCADM_CONFIG" -f -
        "$KCADM" delete "attack-detection/brute-force/users/$id" -r "$realm" --config "$KCADM_CONFIG"
        echo "keycloak: $persona.$tenant already exists in $realm; password set from $tenant-users.env, lockout cleared"
      else
        "$KCADM" create users -r "$realm" --config "$KCADM_CONFIG" -f "$GEN/stand-in-clients/$persona.$tenant.json"
        echo "keycloak: created synthetic user $persona.$tenant in $realm (password in infra/keycloak/.generated/$tenant-users.env)"
      fi
      # The Admin API ignores realmRoles when it creates a user (only a realm import applies them), so the template's
      # roles are granted here; granting a role the user holds already changes nothing.
      roles=$(python3 -I -c 'import json, sys; print(" ".join(json.load(open(sys.argv[1])).get("realmRoles", [])))' \
        "$GEN/stand-in-clients/$persona.$tenant.json")
      for role in $roles; do
        "$KCADM" add-roles -r "$realm" --config "$KCADM_CONFIG" --uusername "$persona.$tenant" --rolename "$role"
      done
      [ -z "$roles" ] || echo "keycloak: $persona.$tenant holds its template roles: $roles"
    done
    # Prove each password works, as the portal signs in (PKCE). A disabled user is reported, not changed.
    for persona in $PERSONAS; do
      if result=$(python3 -I "$LOCAL/native/signin_check.py" "$KEYCLOAK_URL" "$tenant" "$persona.$tenant" \
          "$KC_GEN/$tenant-users.env" 2>&1); then
        echo "keycloak: $result"
      else
        echo "keycloak: $result" >&2
        failed="$failed $persona.$tenant"
      fi
    done
  done
  if [ -n "$failed" ]; then
    echo "keycloak: these synthetic users cannot sign in:$failed" >&2
    return 1
  fi
}

PROVISIONER=rollingstone-tenant-provisioner

platform_step() {
  KCADM_CONFIG="$GEN/kcadm-session.json"
  trap 'rm -f "$KCADM_CONFIG"' RETURN
  [ -f "$KC_GEN/master-provisioner-client.json" ] || die "run the prepare step first"
  kcadm_login
  import_realm rollingstone-platform
  # The provisioner: created once from infra/keycloak/master-provisioner-client.json; re-running updates it.
  local id account
  id=$("$KCADM" get clients -r master --config "$KCADM_CONFIG" -q clientId="$PROVISIONER" --fields id --format csv \
    --noquotes)
  if [ -n "$id" ]; then
    "$KCADM" update "clients/$id" -r master --config "$KCADM_CONFIG" -f "$KC_GEN/master-provisioner-client.json"
    echo "platform: updated $PROVISIONER in the master realm"
  else
    "$KCADM" create clients -r master --config "$KCADM_CONFIG" -f "$KC_GEN/master-provisioner-client.json"
    echo "platform: created $PROVISIONER in the master realm"
  fi
  # Least privilege: create-realm and nothing else, not even the master realm's default roles. Keycloak then makes
  # the provisioner administrator of each realm it creates, and of no other.
  account="service-account-$PROVISIONER"
  "$KCADM" add-roles -r master --config "$KCADM_CONFIG" --uusername "$account" --rolename create-realm
  "$KCADM" remove-roles -r master --config "$KCADM_CONFIG" --uusername "$account" --rolename default-roles-master \
    2>/dev/null || true
  echo "platform: $PROVISIONER holds the master realm roles:"
  "$KCADM" get-roles -r master --config "$KCADM_CONFIG" --uusername "$account" --fields name --format csv --noquotes
  echo "platform: platform operator credentials are in $KC_GEN/platform-users.env (passkey registration at first sign-in)"
}

# The bounded contexts with an event stream and a service user in infra/rabbitmq/definitions.json.tmpl.
RABBITMQ_CONTEXTS="inventory tenant access facility masterdata"

# True once the asynchronous import has created the audit archive, every context's stream and every service user's
# permissions. Output is captured before it is searched: with pipefail, "rabbitmqctl | grep -q" fails whenever grep
# stops reading at its first match and rabbitmqctl is cut off mid-write.
rabbitmq_imported() {
  local audit queues permissions context
  audit=$("$RABBITMQCTL" list_queues -p rollingstone-audit name --silent 2>/dev/null) || return 1
  grep -qx rollingstone.audit.archive <<< "$audit" || return 1
  queues=$("$RABBITMQCTL" list_queues -p rollingstone name --silent 2>/dev/null) || return 1
  grep -qx rollingstone.access.events.facility <<< "$queues" || return 1
  grep -qx rollingstone.access.events.masterdata <<< "$queues" || return 1
  for context in $RABBITMQ_CONTEXTS; do
    grep -qx "rollingstone.$context.events.stream" <<< "$queues" || return 1
    permissions=$("$RABBITMQCTL" list_user_permissions "rollingstone-$context-service" --silent 2>/dev/null) || return 1
    grep -q '^rollingstone[[:space:]]' <<< "$permissions" || return 1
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
  echo "          $RABBITMQ_CONTEXTS: its event stream and its service user (write to its own exchanges only);"
  echo "          the facility and master-data services' queues of access events"
  local users
  users=$("$RABBITMQCTL" list_users --silent 2>/dev/null | awk '{print $1}') || users=""
  if grep -qx guest <<< "$users"; then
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
  # The tenant service reads only its properties file (no shell environment needed): its database, its broker user,
  # its workload key (D7) and the realm key size it applies to every realm it provisions.
  local rsa_key_size="${ROLLINGSTONE_REALM_RSA_KEY_SIZE:-3072}"
  [ "$rsa_key_size" = "3072" ] || [ "$rsa_key_size" = "4096" ] || die "ROLLINGSTONE_REALM_RSA_KEY_SIZE may only be 4096"
  cat > "$GEN/rollingstone-tenant-service.properties" <<PROPS
# Generated by infra/local/native/setup.sh. Local only; never commit.
ROLLINGSTONE_TENANT_DB_URL=jdbc:mysql://$MYSQL_HOST:$MYSQL_PORT/rollingstone_tenant?sslMode=REQUIRED&tlsVersions=TLSv1.3,TLSv1.2
ROLLINGSTONE_TENANT_DB_USERNAME=rs_tenant_app
ROLLINGSTONE_TENANT_DB_PASSWORD=$(generated "$GEN/mysql.env" TENANT_APP_PASSWORD)
ROLLINGSTONE_TENANT_MIGRATION_USERNAME=rs_tenant_migrator
ROLLINGSTONE_TENANT_MIGRATION_PASSWORD=$(generated "$GEN/mysql.env" TENANT_MIGRATOR_PASSWORD)
ROLLINGSTONE_KEYCLOAK_URL=$KEYCLOAK_URL
ROLLINGSTONE_TENANT_SIGNING_KEY=$GEN/keys/services/rollingstone-tenant-service.pem
ROLLINGSTONE_TENANT_ACCESS_URL=http://localhost:$ACCESS_PORT
ROLLINGSTONE_TENANT_PORT=$TENANT_PORT
ROLLINGSTONE_TENANT_MANAGEMENT_PORT=$TENANT_MANAGEMENT_PORT
ROLLINGSTONE_TENANT_JWKS_URL=http://localhost:$TENANT_MANAGEMENT_PORT/actuator/jwks
ROLLINGSTONE_RABBITMQ_HOST=$RABBITMQ_HOST
ROLLINGSTONE_RABBITMQ_PORT=$RABBITMQ_PORT
ROLLINGSTONE_RABBITMQ_USERNAME=rollingstone-tenant-service
ROLLINGSTONE_RABBITMQ_PASSWORD=$(generated "$GEN/rabbitmq.env" RABBITMQ_TENANT_PASSWORD)
ROLLINGSTONE_REALM_RSA_KEY_SIZE=$rsa_key_size
PROPS
  cat > "$GEN/rollingstone-access-service.properties" <<PROPS
# Generated by infra/local/native/setup.sh. Local only; never commit.
ROLLINGSTONE_ACCESS_DB_URL=jdbc:mysql://$MYSQL_HOST:$MYSQL_PORT/rollingstone_access?sslMode=REQUIRED&tlsVersions=TLSv1.3,TLSv1.2
ROLLINGSTONE_ACCESS_DB_USERNAME=rs_access_app
ROLLINGSTONE_ACCESS_DB_PASSWORD=$(generated "$GEN/mysql.env" ACCESS_APP_PASSWORD)
ROLLINGSTONE_ACCESS_MIGRATION_USERNAME=rs_access_migrator
ROLLINGSTONE_ACCESS_MIGRATION_PASSWORD=$(generated "$GEN/mysql.env" ACCESS_MIGRATOR_PASSWORD)
ROLLINGSTONE_KEYCLOAK_URL=$KEYCLOAK_URL
ROLLINGSTONE_ACCESS_SIGNING_KEY=$GEN/keys/services/rollingstone-access-service.pem
ROLLINGSTONE_ACCESS_PORT=$ACCESS_PORT
ROLLINGSTONE_ACCESS_MANAGEMENT_PORT=$ACCESS_MANAGEMENT_PORT
ROLLINGSTONE_RABBITMQ_HOST=$RABBITMQ_HOST
ROLLINGSTONE_RABBITMQ_PORT=$RABBITMQ_PORT
ROLLINGSTONE_RABBITMQ_USERNAME=rollingstone-access-service
ROLLINGSTONE_RABBITMQ_PASSWORD=$(generated "$GEN/rabbitmq.env" RABBITMQ_ACCESS_PASSWORD)
PROPS
  cat > "$GEN/rollingstone-facility-service.properties" <<PROPS
# Generated by infra/local/native/setup.sh. Local only; never commit.
ROLLINGSTONE_FACILITY_DB_URL=jdbc:mysql://$MYSQL_HOST:$MYSQL_PORT/rollingstone_facility?sslMode=REQUIRED&tlsVersions=TLSv1.3,TLSv1.2
ROLLINGSTONE_FACILITY_DB_USERNAME=rs_facility_app
ROLLINGSTONE_FACILITY_DB_PASSWORD=$(generated "$GEN/mysql.env" FACILITY_APP_PASSWORD)
ROLLINGSTONE_FACILITY_MIGRATION_USERNAME=rs_facility_migrator
ROLLINGSTONE_FACILITY_MIGRATION_PASSWORD=$(generated "$GEN/mysql.env" FACILITY_MIGRATOR_PASSWORD)
ROLLINGSTONE_KEYCLOAK_URL=$KEYCLOAK_URL
ROLLINGSTONE_FACILITY_PORT=$FACILITY_PORT
ROLLINGSTONE_FACILITY_MANAGEMENT_PORT=$FACILITY_MANAGEMENT_PORT
ROLLINGSTONE_RABBITMQ_HOST=$RABBITMQ_HOST
ROLLINGSTONE_RABBITMQ_PORT=$RABBITMQ_PORT
ROLLINGSTONE_RABBITMQ_USERNAME=rollingstone-facility-service
ROLLINGSTONE_RABBITMQ_PASSWORD=$(generated "$GEN/rabbitmq.env" RABBITMQ_FACILITY_PASSWORD)
PROPS
  cat > "$GEN/rollingstone-masterdata-service.properties" <<PROPS
# Generated by infra/local/native/setup.sh. Local only; never commit.
ROLLINGSTONE_MASTERDATA_DB_URL=jdbc:mysql://$MYSQL_HOST:$MYSQL_PORT/rollingstone_masterdata?sslMode=REQUIRED&tlsVersions=TLSv1.3,TLSv1.2
ROLLINGSTONE_MASTERDATA_DB_USERNAME=rs_masterdata_app
ROLLINGSTONE_MASTERDATA_DB_PASSWORD=$(generated "$GEN/mysql.env" MASTERDATA_APP_PASSWORD)
ROLLINGSTONE_MASTERDATA_MIGRATION_USERNAME=rs_masterdata_migrator
ROLLINGSTONE_MASTERDATA_MIGRATION_PASSWORD=$(generated "$GEN/mysql.env" MASTERDATA_MIGRATOR_PASSWORD)
ROLLINGSTONE_KEYCLOAK_URL=$KEYCLOAK_URL
ROLLINGSTONE_MASTERDATA_PORT=$MASTERDATA_PORT
ROLLINGSTONE_MASTERDATA_MANAGEMENT_PORT=$MASTERDATA_MANAGEMENT_PORT
ROLLINGSTONE_RABBITMQ_HOST=$RABBITMQ_HOST
ROLLINGSTONE_RABBITMQ_PORT=$RABBITMQ_PORT
ROLLINGSTONE_RABBITMQ_USERNAME=rollingstone-masterdata-service
ROLLINGSTONE_RABBITMQ_PASSWORD=$(generated "$GEN/rabbitmq.env" RABBITMQ_MASTERDATA_PASSWORD)
PROPS
  echo "env: wrote $LOCAL/.env.native and, in $GEN, the properties files of the inventory, tenant, access, facility"
  echo "     and master-data services (inventory :$SERVICE_PORT/:$MANAGEMENT_PORT, tenant :$TENANT_PORT/:$TENANT_MANAGEMENT_PORT,"
  echo "     access :$ACCESS_PORT/:$ACCESS_MANAGEMENT_PORT, facility :$FACILITY_PORT/:$FACILITY_MANAGEMENT_PORT,"
  echo "     master data :$MASTERDATA_PORT/:$MASTERDATA_MANAGEMENT_PORT; realm key RSA $rsa_key_size)"
}

check_step() {
  [ -f "$GEN/mysql.env" ] || die "run the prepare step first"
  echo "check: runtime user over TLS"
  MYSQL_PWD="$(generated "$GEN/mysql.env" INVENTORY_APP_PASSWORD)" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" \
    -u rs_inventory_app --ssl-mode=REQUIRED -N -e \
    "SELECT CURRENT_USER(), @@version, (SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME='Ssl_version');"
  MYSQL_PWD="$(generated "$GEN/mysql.env" TENANT_APP_PASSWORD)" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" \
    -u rs_tenant_app --ssl-mode=REQUIRED -N -e \
    "SELECT CURRENT_USER(), @@version, (SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME='Ssl_version');"
  MYSQL_PWD="$(generated "$GEN/mysql.env" ACCESS_APP_PASSWORD)" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" \
    -u rs_access_app --ssl-mode=REQUIRED -N -e \
    "SELECT CURRENT_USER(), @@version, (SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME='Ssl_version');"
  MYSQL_PWD="$(generated "$GEN/mysql.env" FACILITY_APP_PASSWORD)" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" \
    -u rs_facility_app --ssl-mode=REQUIRED -N -e \
    "SELECT CURRENT_USER(), @@version, (SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME='Ssl_version');"
  MYSQL_PWD="$(generated "$GEN/mysql.env" MASTERDATA_APP_PASSWORD)" "$MYSQL_CLIENT" -h "$MYSQL_HOST" -P "$MYSQL_PORT" \
    -u rs_masterdata_app --ssl-mode=REQUIRED -N -e \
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
  platform) platform_step ;;
  rabbitmq) rabbitmq_step ;;
  env) env_step ;;
  check) check_step ;;
  all)
    prepare; mysql_step; platform_step; rabbitmq_step; env_step
    echo "next: start rollingstone-tenant-service, provision the tenants with infra/local/api/tenant-api.sh, then run"
    echo "      $0 keycloak && $0 check"
    ;;
  *) die "unknown step '$1' (prepare | mysql | platform | rabbitmq | env | keycloak | check | all)" ;;
esac

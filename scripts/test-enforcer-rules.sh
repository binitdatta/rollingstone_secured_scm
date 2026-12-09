#!/usr/bin/env bash
# Negative tests for the Maven Enforcer rules in platform/rollingstone-parent/pom.xml.
# Each "banned-*" fixture must fail validation; each "allowed-*" fixture must pass.
# Implements: docs/plan/PHASE-2-FOUNDATION.md §1 "Rules"; DEV-01, DEV-09; FEDRAMP §4 "Passwords", §5 "Enforcement"
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
./mvnw -q -B -pl platform/rollingstone-bom,platform/rollingstone-parent install -DskipTests
fail=0
for dir in platform/rollingstone-parent/src/test/enforcer/*/; do
  name="$(basename "$dir")"
  log="$(mktemp)"
  if ./mvnw -B -f "$dir/pom.xml" validate >"$log" 2>&1; then result=pass; else result=fail; fi
  case "$name" in
    banned-*)
      if [[ $result == fail ]] && grep -q 'Banned dependency' "$log"; then echo "ok   $name rejected"
      else echo "FAIL $name was not rejected by the enforcer"; tail -30 "$log"; fail=1; fi ;;
    allowed-*)
      if [[ $result == pass ]]; then echo "ok   $name accepted"
      else echo "FAIL $name was rejected"; tail -30 "$log"; fail=1; fi ;;
  esac
  rm -f "$log"
done
exit $fail

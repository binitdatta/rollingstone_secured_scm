#!/usr/bin/env bash
# Scans the test reports (stdout/stderr captured by Surefire and Failsafe) for tokens and secrets, as a second line of
# defence behind LogLeakCheckExtension. Patterns match the test kit's LogLeakScanner.
# Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Redaction", §4.2 "integration"; Phase 2 AC7
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
files=$(find "$root" -path '*/target/surefire-reports/*' -o -path '*/target/failsafe-reports/*' | grep -E '\.(txt|xml)$' || true)
if [ -z "$files" ]; then
  echo "scan-test-logs: no test reports found; run the tests first" >&2
  exit 1
fi

patterns=(
  'eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}'
  '-----BEGIN (RSA |EC )?PRIVATE KEY-----'
  '[Bb]earer [A-Za-z0-9._~+/-]{20,}'
  'client_secret=[^&[:space:]]{4,}'
)
found=0
for pattern in "${patterns[@]}"; do
  # Report file and line number only, never the matched value.
  hits=$(echo "$files" | xargs grep -nE -- "$pattern" 2>/dev/null | cut -d: -f1-2 || true)
  if [ -n "$hits" ]; then
    echo "::error::token- or secret-shaped text in test output (pattern: $pattern):"
    echo "$hits" | sed "s#^$root/##" | head -20
    found=1
  fi
done
count=$(echo "$files" | wc -l | tr -d ' ')
echo "scan-test-logs: scanned $count report file(s)"
exit "$found"

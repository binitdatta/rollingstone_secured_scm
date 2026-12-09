#!/usr/bin/env bash
# Fails if any non-merge commit in BASE..HEAD lacks an "Implements:" line in its message.
# Usage: scripts/check-citations.sh BASE HEAD   (BASE may be empty or all zeros for a new branch: then only HEAD)
# Implements: CLAUDE.md "Every change cites the section(s) it implements"; docs/plan/PHASE-2-FOUNDATION.md §4.2 "validate"
set -euo pipefail

base="${1:-}"
head="${2:-HEAD}"
if [ -z "$base" ] || [[ "$base" =~ ^0+$ ]]; then
  range="$head^!"
else
  range="$base..$head"
fi

missing=0
checked=0
for commit in $(git rev-list --no-merges "$range"); do
  checked=$((checked + 1))
  if ! git log -1 --format=%B "$commit" | grep -qE '^Implements: .+'; then
    echo "::error::commit $(git log -1 --format='%h %s' "$commit") has no 'Implements:' line"
    missing=$((missing + 1))
  fi
done
echo "citation check: $checked commit(s) checked, $missing without an Implements: line"
[ "$missing" -eq 0 ]

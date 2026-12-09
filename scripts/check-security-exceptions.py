#!/usr/bin/env python3
"""Validate security/exceptions.yaml and generate scanner ignore files from it.

Usage:
  check-security-exceptions.py validate [--today YYYY-MM-DD]
  check-security-exceptions.py grype-config OUTPUT

Enforces the register as documented in security/exceptions.yaml: every entry is complete, has an owner and a
different approver, and expires within 90 days; every suppression in a scanner configuration names an entry.

Implements: FEDRAMP §13 "Testing and release", §14 "Remediation"; docs/plan/PHASE-2-FOUNDATION.md §4.2 "sca-sbom"
"""

from __future__ import annotations

import datetime as dt
import pathlib
import re
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
REGISTER = ROOT / "security" / "exceptions.yaml"
SUPPRESSION_FILES = [
    ROOT / "security" / "spotbugs-exclude.xml",
    ROOT / "security" / "dependency-check-suppressions.xml",
]
TOOLS = {"grype", "trivy", "dependency-check", "spotbugs", "semgrep", "pip-audit"}
SEVERITIES = {"critical", "high", "medium", "low"}
REQUIRED = ("id", "tool", "finding", "component", "severity", "justification", "owner", "approved_by", "expires")
ID_PATTERN = re.compile(r"RS-EXC-\d{4}")
MAX_DAYS = 90


def load() -> list[dict]:
    data = yaml.safe_load(REGISTER.read_text()) or {}
    entries = data.get("exceptions") or []
    if not isinstance(entries, list):
        raise SystemExit("security/exceptions.yaml: exceptions must be a list")
    return entries


def validate(today: dt.date) -> int:
    errors: list[str] = []
    ids: set[str] = set()
    for entry in load():
        entry_id = str(entry.get("id", "<missing id>"))
        missing = [field for field in REQUIRED if not str(entry.get(field, "")).strip()]
        if missing:
            errors.append(f"{entry_id}: missing {', '.join(missing)}")
            continue
        if not ID_PATTERN.fullmatch(entry_id) or entry_id in ids:
            errors.append(f"{entry_id}: ids must be unique and look like RS-EXC-0001")
        ids.add(entry_id)
        if entry["tool"] not in TOOLS:
            errors.append(f"{entry_id}: unknown tool {entry['tool']}")
        if entry["severity"] not in SEVERITIES:
            errors.append(f"{entry_id}: unknown severity {entry['severity']}")
        if str(entry["approved_by"]).strip() == str(entry["owner"]).strip():
            errors.append(f"{entry_id}: approved_by must differ from owner")
        try:
            expires = entry["expires"] if isinstance(entry["expires"], dt.date) else dt.date.fromisoformat(
                str(entry["expires"]))
        except ValueError:
            errors.append(f"{entry_id}: expires is not a YYYY-MM-DD date")
            continue
        if expires < today:
            errors.append(f"{entry_id}: expired on {expires}")
        elif (expires - today).days > MAX_DAYS:
            errors.append(f"{entry_id}: expires more than {MAX_DAYS} days from today")

    for path in SUPPRESSION_FILES:
        text = path.read_text()
        blocks = re.findall(r"<(?:Match|suppress)\b.*?</(?:Match|suppress)>", text, flags=re.S)
        referenced = set(ID_PATTERN.findall(text))
        if len(blocks) > len(referenced):
            errors.append(f"{path.relative_to(ROOT)}: every suppression must name an exceptions.yaml id")
        for ref in sorted(referenced - ids):
            errors.append(f"{path.relative_to(ROOT)}: {ref} is not in exceptions.yaml")

    for error in errors:
        print(f"::error file=security/exceptions.yaml::{error}")
    print(f"security exceptions: {len(ids)} entries, {len(errors)} errors")
    return 1 if errors else 0


def grype_config(output: str) -> int:
    ignores = [
        {"vulnerability": entry["finding"], "package": {"name": entry["component"]}}
        for entry in load()
        if entry.get("tool") == "grype"
    ]
    pathlib.Path(output).write_text(yaml.safe_dump({"ignore": ignores}, sort_keys=False))
    print(f"wrote {len(ignores)} grype ignore rule(s) to {output}")
    return 0


def main(argv: list[str]) -> int:
    if len(argv) >= 2 and argv[1] == "validate":
        today = dt.date.today()
        if len(argv) == 4 and argv[2] == "--today":
            today = dt.date.fromisoformat(argv[3])
        return validate(today)
    if len(argv) == 3 and argv[1] == "grype-config":
        return grype_config(argv[2])
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))

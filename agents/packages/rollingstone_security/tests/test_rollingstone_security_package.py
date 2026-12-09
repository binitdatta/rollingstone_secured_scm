"""Traceability test: the package carries its spec citation (CLAUDE.md "Source of truth")."""

import rollingstone_security


def test_package_cites_the_sections_it_implements():
    assert "FEDRAMP §6" in rollingstone_security.__implements__ or "DEV-11" in rollingstone_security.__implements__

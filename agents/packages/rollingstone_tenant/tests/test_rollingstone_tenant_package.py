"""Traceability test: the package carries its spec citation (CLAUDE.md "Source of truth")."""

import rollingstone_tenant


def test_package_cites_the_sections_it_implements():
    assert "FEDRAMP §6" in rollingstone_tenant.__implements__ or "DEV-11" in rollingstone_tenant.__implements__

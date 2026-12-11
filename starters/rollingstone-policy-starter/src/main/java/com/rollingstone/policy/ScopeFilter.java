package com.rollingstone.policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The caller's scope as an SQL predicate, so lists are filtered in the query together with the tenant predicate,
 * never in memory after loading (ADR-0006 §4; DEV-02 control 3). The predicate uses named parameters prefixed
 * {@code scope_}; column names are fixed by the calling code and checked here.
 *
 * <p>Implements: ADR-0006 §4 "Lists are filtered in SQL"; DEV-02 control 3; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.3.
 */
public final class ScopeFilter {

    private static final Pattern COLUMN = Pattern.compile("[a-z][a-z0-9_]{0,63}(\\.[a-z][a-z0-9_]{0,63})?");

    /** An SQL fragment and its parameters, e.g. {@code (warehouse_id = :scope_f0)}. */
    public record Predicate(String sql, Map<String, Object> params) {
    }

    private final boolean unrestricted;
    private final List<ScopeGrant> grants;

    private ScopeFilter(boolean unrestricted, List<ScopeGrant> grants) {
        this.unrestricted = unrestricted;
        this.grants = List.copyOf(grants);
    }

    /** A workload acting for itself: its client's scopes decide, not facility scopes (ADR-0006 §4). */
    public static ScopeFilter unrestricted() {
        return new ScopeFilter(true, List.of());
    }

    /** Nothing: no scope record, a disabled user, or no tenant. */
    public static ScopeFilter none() {
        return new ScopeFilter(false, List.of());
    }

    public static ScopeFilter of(List<ScopeGrant> grants) {
        return new ScopeFilter(false, grants);
    }

    public boolean isNone() {
        return !unrestricted && grants.isEmpty();
    }

    /**
     * @param facilityColumn the warehouse column; required
     * @param zoneColumn the zone column, or {@code null} if the rows have no zone
     * @param ownerColumn the owner column, or {@code null} if the rows have no owner
     */
    public Predicate predicate(String facilityColumn, String zoneColumn, String ownerColumn) {
        column(facilityColumn);
        if (zoneColumn != null) {
            column(zoneColumn);
        }
        if (ownerColumn != null) {
            column(ownerColumn);
        }
        if (unrestricted) {
            return new Predicate("1 = 1", Map.of());
        }
        if (grants.isEmpty()) {
            return new Predicate("1 = 0", Map.of());
        }
        Map<String, Object> params = new LinkedHashMap<>();
        List<String> clauses = new ArrayList<>();
        for (int i = 0; i < grants.size(); i++) {
            ScopeGrant grant = grants.get(i);
            List<String> parts = new ArrayList<>();
            if (!ScopeGrant.ALL.equals(grant.facility())) {
                parts.add(facilityColumn + " = :scope_f" + i);
                params.put("scope_f" + i, grant.facility());
            }
            if (grant.zone() != null && zoneColumn != null) {
                parts.add("(" + zoneColumn + " IS NULL OR " + zoneColumn + " = :scope_z" + i + ")");
                params.put("scope_z" + i, grant.zone());
            }
            if (grant.owner() != null && ownerColumn != null) {
                parts.add("(" + ownerColumn + " IS NULL OR " + ownerColumn + " = :scope_o" + i + ")");
                params.put("scope_o" + i, grant.owner());
            }
            clauses.add(parts.isEmpty() ? "1 = 1" : "(" + String.join(" AND ", parts) + ")");
        }
        return new Predicate("(" + String.join(" OR ", clauses) + ")", params);
    }

    /**
     * The predicate for tenant-level reference data (items, partners), which belongs to no facility: the facility
     * dimension does not narrow it, an owner grant does. Rows without an owner are visible to every scoped caller.
     *
     * @param ownerColumn the owner column; required
     */
    public Predicate ownerPredicate(String ownerColumn) {
        column(ownerColumn);
        if (unrestricted) {
            return new Predicate("1 = 1", Map.of());
        }
        if (grants.isEmpty()) {
            return new Predicate("1 = 0", Map.of());
        }
        Map<String, Object> params = new LinkedHashMap<>();
        List<String> clauses = new ArrayList<>();
        for (int i = 0; i < grants.size(); i++) {
            ScopeGrant grant = grants.get(i);
            if (grant.owner() == null) {
                return new Predicate("1 = 1", Map.of());
            }
            clauses.add("(" + ownerColumn + " IS NULL OR " + ownerColumn + " = :scope_o" + i + ")");
            params.put("scope_o" + i, grant.owner());
        }
        return new Predicate("(" + String.join(" OR ", clauses) + ")", params);
    }

    private static void column(String name) {
        if (name == null || !COLUMN.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid column name: " + name);
        }
    }
}

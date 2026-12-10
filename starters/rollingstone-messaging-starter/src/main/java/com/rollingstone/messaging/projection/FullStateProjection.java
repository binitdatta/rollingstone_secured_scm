package com.rollingstone.messaging.projection;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Applies a full-state "changed" event (WMS §17 revision R6) to a projection table the consuming service owns, keyed by
 * tenant and aggregate ID. A row is replaced only by a newer aggregate version, so out-of-order or replayed events
 * never move a projection backwards. Call it from a {@code DomainEventHandler}, inside the inbox transaction.
 *
 * <p>A projection table has the columns {@code tenant_id}, {@code aggregate_id}, {@code aggregate_version} and its
 * data columns, with the primary key {@code (tenant_id, aggregate_id)}. Table and column names are fixed by the
 * calling code and checked here; values are always bound parameters.
 *
 * <p>Implements: WMS §03 (consumers own their projections), §17 "Reliability"; DEV-02 control 3; ADR-0005 §3.
 */
@TenantScopedSqlAccess(justification = "Projection upserts: explicit tenant on every statement")
public class FullStateProjection {

    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    private final JdbcClient jdbc;

    public FullStateProjection(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /** @return {@code true} if the row was inserted or replaced; {@code false} if the stored version is the same or newer */
    public boolean apply(TenantKey tenant, String table, String aggregateId, long aggregateVersion,
            Map<String, ?> columns) {
        identifier(table);
        columns.keySet().forEach(FullStateProjection::identifier);
        Long stored = jdbc.sql("SELECT aggregate_version FROM " + table
                + " WHERE tenant_id = :tenant AND aggregate_id = :aggregate FOR UPDATE")
                .param("tenant", tenant.value())
                .param("aggregate", aggregateId)
                .query(Long.class)
                .optional()
                .orElse(null);
        if (stored != null && stored >= aggregateVersion) {
            return false;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        columns.forEach((column, value) -> params.put("c_" + column, value));
        params.put("tenant", tenant.value());
        params.put("aggregate", aggregateId);
        params.put("version", aggregateVersion);
        String sql;
        if (stored == null) {
            sql = "INSERT INTO " + table + " (tenant_id, aggregate_id, aggregate_version"
                    + columns.keySet().stream().map(column -> ", " + column).collect(Collectors.joining())
                    + ") VALUES (:tenant, :aggregate, :version"
                    + columns.keySet().stream().map(column -> ", :c_" + column).collect(Collectors.joining()) + ")";
        }
        else {
            sql = "UPDATE " + table + " SET aggregate_version = :version"
                    + columns.keySet().stream().map(column -> ", " + column + " = :c_" + column).collect(Collectors.joining())
                    + " WHERE tenant_id = :tenant AND aggregate_id = :aggregate";
        }
        jdbc.sql(sql).params(params).update();
        return true;
    }

    public Long version(TenantKey tenant, String table, String aggregateId) {
        identifier(table);
        return jdbc.sql("SELECT aggregate_version FROM " + table + " WHERE tenant_id = :tenant AND aggregate_id = :aggregate")
                .param("tenant", tenant.value())
                .param("aggregate", aggregateId)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    private static void identifier(String name) {
        if (name == null || !IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid table or column name: " + name);
        }
    }
}

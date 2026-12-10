package com.rollingstone.tenantservice.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;
import com.rollingstone.tenantservice.domain.Tenant;
import com.rollingstone.tenantservice.domain.TenantStatus;

/**
 * Tenant rows. Every statement names its tenant explicitly: there is no query across tenants (DEV-02 control 3).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; WMS §14, §18, §19 "Concurrency"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Tenant registry rows, keyed by the tenant itself")
public class TenantStore {

    private final JdbcClient jdbc;

    public TenantStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Tenant> find(TenantKey tenant) {
        return jdbc.sql("""
                SELECT tenant_id, display_name, status, tier, cell, realm, issuer, request_hash, version, created_at,
                       activated_at, suspended_at
                FROM tenant WHERE tenant_id = :tenant""")
                .param("tenant", tenant.value())
                .query(TenantStore::map)
                .optional();
    }

    /** Reserves the key. A concurrent reservation of the same key fails with a duplicate key. */
    public void insert(TenantKey tenant, String displayName, String tier, String cell, String realm, String issuer,
            String requestHash, Instant now) {
        jdbc.sql("""
                INSERT INTO tenant (tenant_id, display_name, status, tier, cell, realm, issuer, request_hash, version,
                                    created_at, updated_at)
                VALUES (:tenant, :name, 'PROVISIONING', :tier, :cell, :realm, :issuer, :hash, 1, :now, :now)""")
                .param("tenant", tenant.value())
                .param("name", displayName)
                .param("tier", tier)
                .param("cell", cell)
                .param("realm", realm)
                .param("issuer", issuer)
                .param("hash", requestHash)
                .param("now", Timestamp.from(now))
                .update();
    }

    /**
     * Moves the tenant from one status to another if it is still at {@code expectedVersion} (optimistic concurrency).
     *
     * @return whether the row changed
     */
    public boolean transition(TenantKey tenant, long expectedVersion, TenantStatus from, TenantStatus to, Instant now) {
        return jdbc.sql("""
                UPDATE tenant SET status = :to, version = version + 1, updated_at = :now,
                       activated_at = CASE WHEN :to = 'ACTIVE' THEN :now ELSE activated_at END,
                       suspended_at = CASE WHEN :to = 'SUSPENDED' THEN :now ELSE suspended_at END
                WHERE tenant_id = :tenant AND version = :version AND status = :from""")
                .param("to", to.name())
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("version", expectedVersion)
                .param("from", from.name())
                .update() == 1;
    }

    public Map<String, Boolean> featureFlags(TenantKey tenant) {
        Map<String, Boolean> flags = new LinkedHashMap<>();
        jdbc.sql("SELECT flag, enabled FROM tenant_feature_flag WHERE tenant_id = :tenant ORDER BY flag")
                .param("tenant", tenant.value())
                .query((rs, n) -> flags.put(rs.getString("flag"), rs.getBoolean("enabled")))
                .list();
        return flags;
    }

    private static Tenant map(ResultSet rs, int row) throws SQLException {
        return new Tenant(rs.getString("tenant_id"), rs.getString("display_name"), TenantStatus.valueOf(rs.getString("status")),
                rs.getString("tier"), rs.getString("cell"), rs.getString("realm"), rs.getString("issuer"),
                rs.getString("request_hash"), rs.getLong("version"), instant(rs, "created_at"),
                instant(rs, "activated_at"), instant(rs, "suspended_at"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}

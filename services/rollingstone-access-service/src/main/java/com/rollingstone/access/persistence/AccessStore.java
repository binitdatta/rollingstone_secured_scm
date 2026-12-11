package com.rollingstone.access.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.access.domain.UserAccess;
import com.rollingstone.policy.AccessEventPayloads;
import com.rollingstone.policy.ScopeGrant;
import com.rollingstone.policy.UserScopes;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Scope assignments and user status, with optimistic concurrency on the aggregate version and a history row per
 * version. Every statement names the tenant (DEV-02 control 3).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; ADR-0006 §3; WMS §19 "Concurrency"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Access service persistence: JDBC with an explicit tenant on every statement")
public class AccessStore {

    public enum Change {
        SCOPES, DISABLED
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AccessStore(DataSource dataSource, JsonMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    /** The user's access, or the version-0 default if nothing was ever set. */
    public UserAccess find(TenantKey tenant, String subject) {
        return record(tenant, subject).orElseGet(() -> UserAccess.none(subject));
    }

    /** The stored record only: empty for a user whose scopes were never set. */
    public Optional<UserAccess> record(TenantKey tenant, String subject) {
        return jdbc.sql("SELECT status, version FROM user_access WHERE tenant_id = :tenant AND subject = :subject")
                .param("tenant", tenant.value())
                .param("subject", subject)
                .query((row, n) -> new UserAccess(subject, UserScopes.Status.valueOf(row.getString("status")),
                        grants(tenant, subject), row.getLong("version")))
                .optional();
    }

    /**
     * Writes a new version of the user's access if the stored version is still {@code expectedVersion} (0: never
     * set), replacing every grant and appending a history row.
     *
     * @return the new state, or empty if the version had moved on (412)
     */
    public Optional<UserAccess> write(TenantKey tenant, String subject, long expectedVersion, UserScopes.Status status,
            List<ScopeGrant> grants, Change change, String changedBy, Instant now) {
        long version = expectedVersion + 1;
        int changed;
        if (expectedVersion == 0) {
            try {
                changed = jdbc.sql("INSERT INTO user_access (tenant_id, subject, status, version, updated_at,"
                        + " updated_by) VALUES (:tenant, :subject, :status, 1, :now, :by)")
                        .param("tenant", tenant.value())
                        .param("subject", subject)
                        .param("status", status.name())
                        .param("now", Timestamp.from(now))
                        .param("by", changedBy)
                        .update();
            }
            catch (DuplicateKeyException ex) {
                changed = 0; // written concurrently since version 0 was read
            }
        }
        else {
            changed = jdbc.sql("UPDATE user_access SET status = :status, version = :version, updated_at = :now,"
                    + " updated_by = :by WHERE tenant_id = :tenant AND subject = :subject AND version = :expected")
                    .param("status", status.name())
                    .param("version", version)
                    .param("now", Timestamp.from(now))
                    .param("by", changedBy)
                    .param("tenant", tenant.value())
                    .param("subject", subject)
                    .param("expected", expectedVersion)
                    .update();
        }
        if (changed == 0) {
            return Optional.empty();
        }
        jdbc.sql("DELETE FROM user_scope WHERE tenant_id = :tenant AND subject = :subject")
                .param("tenant", tenant.value())
                .param("subject", subject)
                .update();
        for (ScopeGrant grant : grants) {
            jdbc.sql("INSERT INTO user_scope (tenant_id, subject, facility, zone, owner)"
                    + " VALUES (:tenant, :subject, :facility, :zone, :owner)")
                    .param("tenant", tenant.value())
                    .param("subject", subject)
                    .param("facility", grant.facility())
                    .param("zone", grant.zone())
                    .param("owner", grant.owner())
                    .update();
        }
        jdbc.sql("INSERT INTO user_access_history (tenant_id, subject, version, status, scopes, change_type, changed_by,"
                + " changed_at) VALUES (:tenant, :subject, :version, :status, :scopes, :change, :by, :now)")
                .param("tenant", tenant.value())
                .param("subject", subject)
                .param("version", version)
                .param("status", status.name())
                .param("scopes", json.writeValueAsString(AccessEventPayloads.grants(grants)))
                .param("change", change.name())
                .param("by", changedBy)
                .param("now", Timestamp.from(now))
                .update();
        return Optional.of(new UserAccess(subject, status, grants, version));
    }

    /** Versions of the user's access, newest first. */
    public List<HistoryEntry> history(TenantKey tenant, String subject) {
        return jdbc.sql("SELECT version, status, scopes, change_type, changed_by, changed_at FROM user_access_history"
                + " WHERE tenant_id = :tenant AND subject = :subject ORDER BY version DESC")
                .param("tenant", tenant.value())
                .param("subject", subject)
                .query((row, n) -> new HistoryEntry(row.getLong("version"),
                        UserScopes.Status.valueOf(row.getString("status")),
                        AccessEventPayloads.grants(json.readTree(row.getString("scopes"))),
                        Change.valueOf(row.getString("change_type")), row.getString("changed_by"),
                        row.getTimestamp("changed_at").toInstant()))
                .list();
    }

    public record HistoryEntry(long version, UserScopes.Status status, List<ScopeGrant> grants, Change change,
            String changedBy, Instant changedAt) {
    }

    private List<ScopeGrant> grants(TenantKey tenant, String subject) {
        return jdbc.sql("SELECT facility, zone, owner FROM user_scope WHERE tenant_id = :tenant AND subject = :subject"
                + " ORDER BY id")
                .param("tenant", tenant.value())
                .param("subject", subject)
                .query((row, n) -> new ScopeGrant(row.getString("facility"), row.getString("zone"),
                        row.getString("owner")))
                .list();
    }
}

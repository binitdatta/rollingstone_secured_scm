package com.rollingstone.tenantservice.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;
import com.rollingstone.tenantservice.domain.ProvisioningRun;
import com.rollingstone.tenantservice.domain.ProvisioningRun.StepRecord;
import com.rollingstone.tenantservice.domain.ProvisioningStep;

/**
 * Provisioning attempts and their steps (decision D4), always for one named tenant (DEV-02 control 3).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; WMS §14 "Provisioning"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Provisioning attempts of one named tenant")
public class ProvisioningStore {

    private static final int ERROR_LENGTH = 255;

    private final JdbcClient jdbc;

    public ProvisioningStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public ProvisioningRun start(TenantKey tenant, int attempt, String idempotencyKey, String requestedBy, Instant now) {
        String runId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO provisioning_run (run_id, tenant_id, attempt, status, idempotency_key, requested_by,
                                              created_at, updated_at)
                VALUES (:run, :tenant, :attempt, 'RUNNING', :key, :requestedBy, :now, :now)""")
                .param("run", runId)
                .param("tenant", tenant.value())
                .param("attempt", attempt)
                .param("key", idempotencyKey)
                .param("requestedBy", requestedBy)
                .param("now", Timestamp.from(now))
                .update();
        return latest(tenant).orElseThrow();
    }

    /** The latest attempt, with its steps. */
    /**
     * Reopens a completed run so that steps added since it completed run too (a provisioning upgrade).
     *
     * @return false if the run is not completed (another request reopened it)
     */
    public boolean reopen(TenantKey tenant, String runId, Instant now) {
        return jdbc.sql("""
                UPDATE provisioning_run SET status = 'RUNNING', completed_at = NULL, updated_at = :now
                WHERE tenant_id = :tenant AND run_id = :run AND status = 'COMPLETED'""")
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("run", runId)
                .update() == 1;
    }

    public Optional<ProvisioningRun> latest(TenantKey tenant) {
        return jdbc.sql("""
                SELECT run_id, tenant_id, attempt, status, idempotency_key, last_error, realm_removed, created_at,
                       completed_at
                FROM provisioning_run WHERE tenant_id = :tenant ORDER BY attempt DESC LIMIT 1""")
                .param("tenant", tenant.value())
                .query(ProvisioningStore::map)
                .optional()
                .map(run -> run.withSteps(steps(tenant, run.runId())));
    }

    /** Whether {@code runId} is one of this tenant's attempts: realms are marked with the attempt that created them. */
    public boolean isAttemptOf(TenantKey tenant, String runId) {
        return jdbc.sql("SELECT COUNT(*) FROM provisioning_run WHERE tenant_id = :tenant AND run_id = :run")
                .param("tenant", tenant.value())
                .param("run", runId)
                .query(Long.class).single() > 0;
    }

    /** Takes the attempt's lease if nobody holds an unexpired one. */
    public boolean claim(TenantKey tenant, String runId, String owner, Instant now, Instant until) {
        return jdbc.sql("""
                UPDATE provisioning_run SET lease_owner = :owner, lease_until = :until, updated_at = :now
                WHERE tenant_id = :tenant AND run_id = :run AND status = 'RUNNING'
                  AND (lease_until IS NULL OR lease_until < :now)""")
                .param("owner", owner)
                .param("until", Timestamp.from(until))
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("run", runId)
                .update() == 1;
    }

    public void release(TenantKey tenant, String runId, String owner) {
        jdbc.sql("""
                UPDATE provisioning_run SET lease_owner = NULL, lease_until = NULL
                WHERE tenant_id = :tenant AND run_id = :run AND lease_owner = :owner""")
                .param("tenant", tenant.value())
                .param("run", runId)
                .param("owner", owner)
                .update();
    }

    /** Records the attempt's last error; it stays RUNNING (a failure after activation is resumed, not undone). */
    public void recordError(TenantKey tenant, String runId, String error, Instant now) {
        jdbc.sql("UPDATE provisioning_run SET last_error = :error, updated_at = :now WHERE tenant_id = :tenant AND run_id = :run")
                .param("error", truncate(error))
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("run", runId)
                .update();
    }

    public void complete(TenantKey tenant, String runId, Instant now) {
        jdbc.sql("""
                UPDATE provisioning_run SET status = 'COMPLETED', last_error = NULL, completed_at = :now, updated_at = :now
                WHERE tenant_id = :tenant AND run_id = :run""")
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("run", runId)
                .update();
    }

    /** @param realmRemoved null when the attempt had created no realm */
    public void fail(TenantKey tenant, String runId, String error, Boolean realmRemoved, Instant now) {
        jdbc.sql("""
                UPDATE provisioning_run SET status = 'FAILED', last_error = :error, realm_removed = :removed,
                       completed_at = :now, updated_at = :now
                WHERE tenant_id = :tenant AND run_id = :run""")
                .param("error", truncate(error))
                .param("removed", realmRemoved)
                .param("now", Timestamp.from(now))
                .param("tenant", tenant.value())
                .param("run", runId)
                .update();
    }

    public void recordStep(TenantKey tenant, String runId, ProvisioningStep step, boolean done, String detail,
            Instant started, Instant finished) {
        jdbc.sql("""
                INSERT INTO provisioning_step (run_id, tenant_id, step, position, status, detail, attempts, started_at,
                                               finished_at)
                VALUES (:run, :tenant, :step, :position, :status, :detail, 1, :started, :finished)
                ON DUPLICATE KEY UPDATE status = VALUES(status), detail = VALUES(detail), attempts = attempts + 1,
                                        started_at = VALUES(started_at), finished_at = VALUES(finished_at)""")
                .param("run", runId)
                .param("tenant", tenant.value())
                .param("step", step.name())
                .param("position", step.ordinal() + 1)
                .param("status", done ? "DONE" : "FAILED")
                .param("detail", truncate(detail))
                .param("started", Timestamp.from(started))
                .param("finished", Timestamp.from(finished))
                .update();
    }

    List<StepRecord> steps(TenantKey tenant, String runId) {
        return jdbc.sql("""
                SELECT step, status, detail, attempts, started_at, finished_at FROM provisioning_step
                WHERE tenant_id = :tenant AND run_id = :run ORDER BY position""")
                .param("tenant", tenant.value())
                .param("run", runId)
                .query((rs, n) -> new StepRecord(ProvisioningStep.valueOf(rs.getString("step")), rs.getString("status"),
                        rs.getString("detail"), rs.getInt("attempts"), TenantStore.instant(rs, "started_at"),
                        TenantStore.instant(rs, "finished_at")))
                .list();
    }

    private static ProvisioningRun map(ResultSet rs, int row) throws SQLException {
        Object removed = rs.getObject("realm_removed");
        return new ProvisioningRun(rs.getString("run_id"), rs.getString("tenant_id"), rs.getInt("attempt"),
                ProvisioningRun.Status.valueOf(rs.getString("status")), rs.getString("idempotency_key"),
                rs.getString("last_error"), removed == null ? null : rs.getBoolean("realm_removed"),
                TenantStore.instant(rs, "created_at"), TenantStore.instant(rs, "completed_at"), List.of());
    }

    private static String truncate(String value) {
        return value == null || value.length() <= ERROR_LENGTH ? value : value.substring(0, ERROR_LENGTH);
    }
}

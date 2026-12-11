package com.rollingstone.masterdata.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.masterdata.domain.ChangeRequest;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeKind;
import com.rollingstone.masterdata.domain.MasterDataTypes.ChangeStatus;
import com.rollingstone.masterdata.domain.MasterDataTypes.TargetType;
import com.rollingstone.policy.ScopeFilter;
import com.rollingstone.security.token.ActorType;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Dual-approval records (ADR-0006 §5). A request is decided once: the decision is a conditional update from PENDING at
 * the expected version, so two approvers racing each other cannot both decide it. Every statement names the tenant
 * (DEV-02 control 3); lists also carry the caller's owner scope (ADR-0006 §4).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.4; ADR-0006 §5; FEDRAMP §11; WMS §19; DEV-02.
 */
@Component
@TenantScopedSqlAccess(justification = "Master-data persistence: JDBC with an explicit tenant on every statement")
public class ChangeRequestStore {

    private static final String COLUMNS = "request_id, kind, target_type, target_id, owner_id, before_state, after_state,"
            + " maker_reason, status, maker_subject, maker_actor_type, made_at, checker_subject, checker_actor_type,"
            + " decided_at, decision_reason, version";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChangeRequestStore(DataSource dataSource, JsonMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
    }

    /**
     * Records a pending request at version 1.
     *
     * @throws DuplicateKeyException if the target has a pending request already
     */
    public void insert(TenantKey tenant, ChangeRequest request) {
        jdbc.sql("INSERT INTO change_request (tenant_id, request_id, kind, target_type, target_id, owner_id, before_state,"
                + " after_state, maker_reason, status, maker_subject, maker_actor_type, made_at, version)"
                + " VALUES (:tenant, :id, :kind, :targetType, :target, :owner, :before, :after, :reason, 'PENDING',"
                + " :maker, :makerType, :made, 1)")
                .param("tenant", tenant.value())
                .param("id", request.requestId())
                .param("kind", request.kind().name())
                .param("targetType", request.targetType().name())
                .param("target", request.targetId())
                .param("owner", request.ownerId())
                .param("before", json.writeValueAsString(request.before()))
                .param("after", json.writeValueAsString(request.after()))
                .param("reason", request.makerReason())
                .param("maker", request.makerSubject())
                .param("makerType", request.makerActorType().name())
                .param("made", Timestamp.from(request.madeAt()))
                .update();
    }

    public Optional<ChangeRequest> find(TenantKey tenant, String requestId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM change_request WHERE tenant_id = :tenant AND request_id = :id")
                .param("tenant", tenant.value())
                .param("id", requestId)
                .query((row, n) -> request(row))
                .optional();
    }

    /** The ID of the target's pending request, if it has one. */
    public Optional<String> pendingFor(TenantKey tenant, TargetType targetType, String targetId) {
        return jdbc.sql("SELECT request_id FROM change_request WHERE tenant_id = :tenant AND status = 'PENDING'"
                + " AND target_type = :type AND target_id = :target")
                .param("tenant", tenant.value())
                .param("type", targetType.name())
                .param("target", targetId)
                .query(String.class)
                .optional();
    }

    /** Requests in the caller's scope, oldest first. */
    public List<ChangeRequest> list(TenantKey tenant, ChangeStatus status, TargetType targetType, String targetId,
            int limit, ScopeFilter scope) {
        ScopeFilter.Predicate owners = scope.ownerPredicate("owner_id");
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM change_request WHERE tenant_id = :tenant AND "
                + owners.sql());
        if (status != null) {
            sql.append(" AND status = :status");
        }
        if (targetType != null) {
            sql.append(" AND target_type = :type");
        }
        if (targetId != null) {
            sql.append(" AND target_id = :target");
        }
        sql.append(" ORDER BY made_at, request_id LIMIT :limit");
        JdbcClient.StatementSpec statement = jdbc.sql(sql.toString())
                .param("tenant", tenant.value())
                .params(owners.params())
                .param("limit", limit);
        if (status != null) {
            statement = statement.param("status", status.name());
        }
        if (targetType != null) {
            statement = statement.param("type", targetType.name());
        }
        if (targetId != null) {
            statement = statement.param("target", targetId);
        }
        return statement.query((row, n) -> request(row)).list();
    }

    /**
     * Decides a pending request at {@code expectedVersion}.
     *
     * @param checker who approved or rejected it; {@code null} for a withdrawal by the maker
     * @return false if it is no longer pending at that version
     */
    public boolean decide(TenantKey tenant, String requestId, long expectedVersion, ChangeStatus status, String checker,
            ActorType checkerType, String reason, Instant now) {
        return jdbc.sql("UPDATE change_request SET status = :status, checker_subject = :checker,"
                + " checker_actor_type = :checkerType, decided_at = :now, decision_reason = :reason,"
                + " version = version + 1"
                + " WHERE tenant_id = :tenant AND request_id = :id AND status = 'PENDING' AND version = :expected")
                .param("status", status.name())
                .param("checker", checker)
                .param("checkerType", checkerType == null ? null : checkerType.name())
                .param("now", Timestamp.from(now))
                .param("reason", reason)
                .param("tenant", tenant.value())
                .param("id", requestId)
                .param("expected", expectedVersion)
                .update() == 1;
    }

    private ChangeRequest request(ResultSet row) throws SQLException {
        Timestamp decided = row.getTimestamp("decided_at");
        String checkerType = row.getString("checker_actor_type");
        return new ChangeRequest(row.getString("request_id"), ChangeKind.valueOf(row.getString("kind")),
                TargetType.valueOf(row.getString("target_type")), row.getString("target_id"), row.getString("owner_id"),
                json.readTree(row.getString("before_state")), json.readTree(row.getString("after_state")),
                row.getString("maker_reason"), ChangeStatus.valueOf(row.getString("status")),
                row.getString("maker_subject"), ActorType.valueOf(row.getString("maker_actor_type")),
                row.getTimestamp("made_at").toInstant(), row.getString("checker_subject"),
                checkerType == null ? null : ActorType.valueOf(checkerType), decided == null ? null : decided.toInstant(),
                row.getString("decision_reason"), row.getLong("version"));
    }
}

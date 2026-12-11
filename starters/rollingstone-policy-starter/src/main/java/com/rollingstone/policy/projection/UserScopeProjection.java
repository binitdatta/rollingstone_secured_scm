package com.rollingstone.policy.projection;

import java.util.Map;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.messaging.projection.FullStateProjection;
import com.rollingstone.policy.AccessEventPayloads;
import com.rollingstone.policy.UserScopeSource;
import com.rollingstone.policy.UserScopes;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * This service's {@code user_scope_projection} (DDL in {@code com/rollingstone/policy/db/user_scope_projection.sql}):
 * read by the evaluator on every scoped request, written only by {@link UserScopeProjectionHandler} from the access
 * context's events (ADR-0006 §3). An access-service outage never blocks a decision, and never widens one.
 *
 * <p>Implements: ADR-0006 §3; WMS §03; DEV-02 control 3.
 */
@TenantScopedSqlAccess(justification = "User scope projection: explicit tenant on every statement")
public class UserScopeProjection implements UserScopeSource {

    static final String TABLE = "user_scope_projection";

    private final JdbcClient jdbc;
    private final FullStateProjection projection;
    private final JsonMapper json;

    public UserScopeProjection(DataSource dataSource, JsonMapper json) {
        this.jdbc = JdbcClient.create(dataSource);
        this.projection = new FullStateProjection(dataSource);
        this.json = json;
    }

    @Override
    public Optional<UserScopes> find(TenantKey tenant, String subject) {
        return jdbc.sql("SELECT aggregate_version, status, scopes FROM " + TABLE
                + " WHERE tenant_id = :tenant AND aggregate_id = :subject")
                .param("tenant", tenant.value())
                .param("subject", subject)
                .query((row, n) -> new UserScopes(subject, UserScopes.Status.valueOf(row.getString("status")),
                        AccessEventPayloads.grants(json.readTree(row.getString("scopes"))),
                        row.getLong("aggregate_version")))
                .optional();
    }

    /** @return {@code true} if applied; {@code false} if the stored version is the same or newer */
    public boolean apply(TenantKey tenant, UserScopes user) {
        return projection.apply(tenant, TABLE, user.subject(), user.version(), Map.of(
                "status", user.status().name(),
                "scopes", json.writeValueAsString(AccessEventPayloads.grants(user.grants()))));
    }
}

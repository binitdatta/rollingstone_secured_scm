package com.rollingstone.facility.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Idempotency keys of non-repeatable operations (WMS §19 "Request controls"), per tenant: the first result is kept
 * and returned again for the same key and request.
 *
 * <p>Implements: WMS §19 "Request controls"; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Facility persistence: JDBC with an explicit tenant on every statement")
public class IdempotencyStore {

    public record Stored(String operation, String requestHash, String response) {
    }

    private final JdbcClient jdbc;

    public IdempotencyStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Stored> find(TenantKey tenant, String key) {
        return jdbc.sql("SELECT operation, request_hash, response FROM idempotency_key"
                + " WHERE tenant_id = :tenant AND idempotency_key = :key")
                .param("tenant", tenant.value())
                .param("key", key)
                .query((row, n) -> new Stored(row.getString("operation"), row.getString("request_hash"),
                        row.getString("response")))
                .optional();
    }

    /** Records the key in the caller's transaction; a concurrent request with the same key fails on the primary key. */
    public void save(TenantKey tenant, String key, String operation, String requestHash, String response, Instant now) {
        jdbc.sql("INSERT INTO idempotency_key (tenant_id, idempotency_key, operation, request_hash, response, created_at)"
                + " VALUES (:tenant, :key, :operation, :hash, :response, :now)")
                .param("tenant", tenant.value())
                .param("key", key)
                .param("operation", operation)
                .param("hash", requestHash)
                .param("response", response)
                .param("now", Timestamp.from(now))
                .update();
    }
}

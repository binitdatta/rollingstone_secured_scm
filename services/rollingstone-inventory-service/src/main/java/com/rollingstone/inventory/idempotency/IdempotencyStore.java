package com.rollingstone.inventory.idempotency;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/**
 * Idempotency-Key records, scoped by tenant and operation (WMS §06 "Reservation", §19 "Request controls").
 *
 * <p>Implements: WMS §06, §19; DEV-02 control 3.
 */
@Component
@TenantScopedSqlAccess(justification = "Idempotency records: explicit tenant on every statement")
public class IdempotencyStore {

    /** A stored request and, once completed, its response. */
    public record Record(String requestHash, Integer status, String body, String etag) {

        public boolean completed() {
            return status != null;
        }
    }

    private final JdbcClient jdbc;

    public IdempotencyStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /**
     * Claims the key inside the caller's transaction. A concurrent request with the same key blocks on the row
     * until this transaction ends, then fails with a duplicate key.
     */
    public void claim(TenantKey tenant, String operation, String key, String requestHash, Instant now) {
        jdbc.sql("""
                INSERT INTO idempotency_record (tenant_id, operation, idempotency_key, request_hash, created_at)
                VALUES (:tenant, :operation, :key, :hash, :now)""")
                .param("tenant", tenant.value())
                .param("operation", operation)
                .param("key", key)
                .param("hash", requestHash)
                .param("now", Timestamp.from(now))
                .update();
    }

    public void complete(TenantKey tenant, String operation, String key, int status, String body, String etag) {
        jdbc.sql("""
                UPDATE idempotency_record SET response_status = :status, response_body = :body, response_etag = :etag
                WHERE tenant_id = :tenant AND operation = :operation AND idempotency_key = :key""")
                .param("status", status)
                .param("body", body)
                .param("etag", etag)
                .param("tenant", tenant.value())
                .param("operation", operation)
                .param("key", key)
                .update();
    }

    public Optional<Record> find(TenantKey tenant, String operation, String key) {
        return jdbc.sql("""
                SELECT request_hash, response_status, response_body, response_etag FROM idempotency_record
                WHERE tenant_id = :tenant AND operation = :operation AND idempotency_key = :key""")
                .param("tenant", tenant.value())
                .param("operation", operation)
                .param("key", key)
                .query((rs, n) -> new Record(rs.getString("request_hash"), (Integer) rs.getObject("response_status"),
                        rs.getString("response_body"), rs.getString("response_etag")))
                .optional();
    }
}

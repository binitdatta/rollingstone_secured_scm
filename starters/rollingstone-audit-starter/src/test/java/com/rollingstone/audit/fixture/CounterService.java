package com.rollingstone.audit.fixture;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.rollingstone.audit.Audited;
import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/** Fixture domain operation: inserts a row, optionally fails after the insert. */
@Service
@TenantScopedSqlAccess(justification = "test fixture")
public class CounterService {

    private final JdbcClient jdbc;

    public CounterService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Audited(action = "fixture.increment", resource = "counter", resourceId = "#name")
    public void increment(TenantKey tenant, String name, boolean fail) {
        jdbc.sql("INSERT INTO counter_event (tenant_id, name) VALUES (:tenant, :name)")
                .param("tenant", tenant.value()).param("name", name).update();
        if (fail) {
            throw new IllegalStateException("fixture failure after the insert");
        }
    }
}

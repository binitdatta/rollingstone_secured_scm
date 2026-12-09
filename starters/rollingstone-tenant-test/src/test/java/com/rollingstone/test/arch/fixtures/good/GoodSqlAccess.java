package com.rollingstone.test.arch.fixtures.good;

import org.springframework.jdbc.core.JdbcTemplate;

import com.rollingstone.tenant.TenantKey;
import com.rollingstone.tenant.TenantScopedSqlAccess;

/** Fixture: compliant explicit-tenant SQL. */
@TenantScopedSqlAccess(justification = "fixture: atomic conditional update")
public class GoodSqlAccess {

    private final JdbcTemplate jdbc;

    public GoodSqlAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public int count(TenantKey tenant) {
        return jdbc.queryForObject("select count(*) from reservation where tenant_id = ?", Integer.class, tenant.value());
    }
}

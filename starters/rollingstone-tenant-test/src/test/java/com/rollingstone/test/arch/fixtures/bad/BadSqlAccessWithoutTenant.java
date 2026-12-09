package com.rollingstone.test.arch.fixtures.bad;

import org.springframework.jdbc.core.JdbcTemplate;

import com.rollingstone.tenant.TenantScopedSqlAccess;

/** Fixture: violates TENANT_SCOPED_SQL_METHODS_TAKE_THE_TENANT. */
@TenantScopedSqlAccess(justification = "fixture")
public class BadSqlAccessWithoutTenant {

    private final JdbcTemplate jdbc;

    public BadSqlAccessWithoutTenant(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public int countAll() {
        return jdbc.queryForObject("select count(*) from reservation", Integer.class);
    }
}

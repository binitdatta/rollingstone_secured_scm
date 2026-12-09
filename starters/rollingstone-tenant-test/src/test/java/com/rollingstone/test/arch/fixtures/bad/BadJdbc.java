package com.rollingstone.test.arch.fixtures.bad;

import org.springframework.jdbc.core.JdbcTemplate;

/** Fixture: violates UNSCOPED_SQL_ONLY_IN_TENANT_SCOPED_SQL_ACCESS. */
public class BadJdbc {

    private final JdbcTemplate jdbc;

    public BadJdbc(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public int count() {
        return jdbc.queryForObject("select count(*) from reservation", Integer.class);
    }
}

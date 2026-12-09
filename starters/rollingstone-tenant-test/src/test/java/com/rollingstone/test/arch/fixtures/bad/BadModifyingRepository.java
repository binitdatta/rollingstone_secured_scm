package com.rollingstone.test.arch.fixtures.bad;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** Fixture: violates MODIFYING_AND_NATIVE_QUERIES_ONLY_IN_TENANT_SCOPED_SQL_ACCESS. */
public interface BadModifyingRepository {

    @Modifying
    @Query("update Widget w set w.name = 'x'")
    int renameAll();

    @Query(value = "select count(*) from widget", nativeQuery = true)
    long countNative();
}

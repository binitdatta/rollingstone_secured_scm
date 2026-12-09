package com.rollingstone.tenant;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class allowed to use native SQL, JDBC or bulk JPQL, i.e. a path the Hibernate tenant filter does not cover.
 * ArchUnit enforces that such access happens only in annotated classes, that every public method takes the tenant
 * ({@link TenantKey} or {@link TenantPartition}) as an explicit parameter, and the cross-tenant coverage gate requires a
 * cross-tenant test for every such method.
 *
 * <p>Implements: DEV-02 control 3; docs/plan/PHASE-2-FOUNDATION.md §2.2 "Paths the filter does not cover".
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface TenantScopedSqlAccess {

    /** Reviewed justification for leaving the Hibernate filter (DEV-02 control 3). */
    String justification();
}

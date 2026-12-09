package com.rollingstone.test.crosstenant;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Marks a negative cross-tenant test and declares what it covers. The test creates a resource as tenant A, then acts as
 * tenant B, expecting 404 for reads and mutations and no change to A's data (ADR-0002). {@link CrossTenantCoverage}
 * fails the build when an endpoint, repository or {@code @TenantScopedSqlAccess} method has no such test.
 *
 * <p>Implements: DEV-02 control 5; FEDRAMP §8 "Higher risk", §14 "Assessment"; docs/plan/PHASE-2-FOUNDATION.md §2.3.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Test
@Tag("cross-tenant")
public @interface CrossTenantTest {

    /** Endpoints covered, as {@code "METHOD /path/pattern"}, e.g. {@code "GET /v1/inventory/reservations/{id}"}. */
    String[] endpoints() default {};

    /** Spring Data repository interfaces covered. */
    Class<?>[] repositories() default {};

    /** {@code @TenantScopedSqlAccess} methods covered, as {@code "SimpleClassName#method"}. */
    String[] sqlAccess() default {};
}

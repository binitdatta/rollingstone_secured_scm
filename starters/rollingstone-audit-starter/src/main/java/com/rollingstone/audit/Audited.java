package com.rollingstone.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a state-changing domain operation. The audit event is written to the outbox in the same transaction as the
 * change: if the audit write fails, the change rolls back. If the operation fails, a FAILURE event is written in its
 * own transaction and the original exception propagates.
 *
 * <p>Implements: FEDRAMP §10 "Coverage"; WMS §15 "Audit"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Captured automatically".
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Audited {

    /** What was done, e.g. {@code inventory.reserve}. */
    String action();

    /** The resource type, e.g. {@code reservation}. */
    String resource();

    /**
     * Optional SpEL for the resource identifier, evaluated after the call with the method arguments by name and
     * {@code #result}, e.g. {@code #result.id()}. Never put secrets or PII in it.
     */
    String resourceId() default "";
}

package com.rollingstone.policy;

/**
 * The answer, with a reason code for the audit trail (ADR-0006 §6) and the rule-set version.
 *
 * <p>Implements: ADR-0006 §4, §6.
 */
public record PolicyDecision(boolean allowed, String reason, String policyVersion) {

    /** Reason codes. Never contain scope lists or token contents. */
    public static final String IN_SCOPE = "in-scope";
    public static final String WORKLOAD = "workload-client-scopes";
    public static final String NO_TENANT = "no-tenant";
    public static final String NO_SCOPE = "no-scope-record";
    public static final String OUT_OF_SCOPE = "out-of-scope";
    public static final String USER_DISABLED = "user-disabled";

    public static PolicyDecision allow(String reason) {
        return new PolicyDecision(true, reason, RollingstonePolicy.VERSION);
    }

    public static PolicyDecision deny(String reason) {
        return new PolicyDecision(false, reason, RollingstonePolicy.VERSION);
    }
}

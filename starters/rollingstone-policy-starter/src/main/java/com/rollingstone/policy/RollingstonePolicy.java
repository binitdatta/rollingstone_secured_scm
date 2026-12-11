package com.rollingstone.policy;

/**
 * The policy decision point (ADR-0006 §1): plain Java, in-process, on the service's BC-FIPS JVM. An OPA or external
 * decision point could implement this interface later, through an amendment to ADR-0006.
 *
 * <p>Implements: ADR-0006 §1, §6; WMS §15 "Policy checks"; G8.
 */
public interface RollingstonePolicy {

    /**
     * The version of the rule set. Raised whenever a rule changes; written into every audit event of a service that
     * uses this starter (FEDRAMP §10 "policy version"; ADR-0006 §6).
     */
    String VERSION = "rollingstone-policy-1";

    PolicyDecision decide(PolicyRequest request);
}

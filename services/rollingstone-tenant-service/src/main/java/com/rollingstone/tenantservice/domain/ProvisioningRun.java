package com.rollingstone.tenantservice.domain;

import java.time.Instant;
import java.util.List;

/**
 * One provisioning attempt and its steps.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 (decision D4).
 */
public record ProvisioningRun(String runId, String tenantKey, int attempt, Status status, String idempotencyKey,
        String lastError, Boolean realmRemoved, Instant createdAt, Instant completedAt, List<StepRecord> steps) {

    public enum Status {
        RUNNING, COMPLETED, FAILED
    }

    /** A step's outcome in this attempt. */
    public record StepRecord(ProvisioningStep step, String status, String detail, int attempts, Instant startedAt,
            Instant finishedAt) {

        public boolean done() {
            return "DONE".equals(status);
        }
    }

    public ProvisioningRun withSteps(List<StepRecord> recorded) {
        return new ProvisioningRun(runId, tenantKey, attempt, status, idempotencyKey, lastError, realmRemoved, createdAt,
                completedAt, List.copyOf(recorded));
    }

    public boolean isDone(ProvisioningStep step) {
        return steps.stream().anyMatch(record -> record.step() == step && record.done());
    }
}

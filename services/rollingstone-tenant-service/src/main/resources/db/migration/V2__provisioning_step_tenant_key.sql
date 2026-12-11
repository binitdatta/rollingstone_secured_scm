-- A provisioning step belongs to one tenant's run: its key includes the tenant, so recordStep's
-- INSERT ... ON DUPLICATE KEY UPDATE can only ever match a row of the tenant it names, and a step row can only
-- reference a run of the same tenant.
-- Implements: DEV-02 control 3 (explicit tenant predicate on every native SQL path); WMS §14 "Isolation"
ALTER TABLE provisioning_run ADD UNIQUE KEY uk_provisioning_run_tenant (tenant_id, run_id);

ALTER TABLE provisioning_step
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (tenant_id, run_id, step),
    DROP INDEX ix_provisioning_step_tenant,
    ADD CONSTRAINT fk_provisioning_step_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES provisioning_run (tenant_id, run_id);

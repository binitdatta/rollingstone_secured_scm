/**
 * Rollingstone cross-tenant test kit: pinned-image Testcontainers, the architecture rules, the {@code @CrossTenantTest}
 * coverage gate and the log leak check. Consumers depend on it in test scope only.
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §2.3, §1 "ArchUnit rules"; DEV-02 control 5; FEDRAMP §8, §10, §14;
 * ADR-0001 §6.
 */
package com.rollingstone.test;

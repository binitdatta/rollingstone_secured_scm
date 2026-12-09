package com.rollingstone.security.fips;

import org.springframework.boot.bootstrap.ConfigurableBootstrapContext;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringApplicationRunListener;

/**
 * Installs BC-FIPS before anything else in a Spring Boot application runs, and fails startup if approved-only mode
 * cannot be established. Registered in {@code META-INF/spring.factories}.
 *
 * <p>Implements: DEV-01; FEDRAMP §7; docs/plan/PHASE-2-FOUNDATION.md §2.1 "FIPS bootstrap".
 */
public class FipsRunListener implements SpringApplicationRunListener {

    public FipsRunListener(SpringApplication application, String[] args) {
        // Required constructor signature for SpringApplicationRunListener.
    }

    @Override
    public void starting(ConfigurableBootstrapContext bootstrapContext) {
        RollingstoneFips.install();
    }
}

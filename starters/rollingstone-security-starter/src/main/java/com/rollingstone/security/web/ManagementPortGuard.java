package com.rollingstone.security.web;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;

/**
 * Fails startup unless Actuator runs on its own management port, separate from the API port.
 *
 * <p>Implements: FEDRAMP §5 "Web/API hardening" (private Actuator endpoints); docs/plan/PHASE-2-FOUNDATION.md §2.1.
 */
public class ManagementPortGuard implements InitializingBean {

    private final Environment environment;

    public ManagementPortGuard(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        String management = environment.getProperty("management.server.port");
        if (management == null || management.isBlank()) {
            throw new IllegalStateException("management.server.port must be set: Actuator runs on a separate, private "
                    + "management port (FEDRAMP §5 \"Web/API hardening\")");
        }
        String server = environment.getProperty("server.port", "8080");
        if (!"0".equals(management) && !"-1".equals(management) && management.equals(server)) {
            throw new IllegalStateException("management.server.port must differ from server.port");
        }
    }
}

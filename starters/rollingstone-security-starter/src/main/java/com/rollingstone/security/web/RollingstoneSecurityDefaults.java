package com.rollingstone.security.web;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Secure defaults added with the lowest precedence: errors never expose stack traces or messages, Actuator exposes
 * only health and metrics, and JPA never keeps sessions open into the view.
 *
 * <p>Implements: FEDRAMP §5 "Web/API hardening"; docs/plan/PHASE-2-FOUNDATION.md §2.1 "Deny by default".
 */
public class RollingstoneSecurityDefaults implements EnvironmentPostProcessor {

    static final String SOURCE_NAME = "rollingstoneSecurityDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("server.error.include-stacktrace", "never");
        defaults.put("server.error.include-message", "never");
        defaults.put("server.error.include-binding-errors", "never");
        defaults.put("server.error.include-exception", "false");
        defaults.put("server.error.whitelabel.enabled", "false");
        defaults.put("server.server-header", "");
        defaults.put("spring.mvc.problemdetails.enabled", "true");
        defaults.put("spring.jpa.open-in-view", "false");
        defaults.put("management.endpoints.web.exposure.include", "health,prometheus");
        defaults.put("management.endpoint.health.show-details", "never");
        defaults.put("management.endpoint.health.probes.enabled", "true");
        defaults.put("management.endpoints.access.default", "read-only");
        environment.getPropertySources().addLast(new MapPropertySource(SOURCE_NAME, defaults));
    }
}

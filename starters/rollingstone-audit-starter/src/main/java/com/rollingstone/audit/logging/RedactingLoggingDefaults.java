package com.rollingstone.audit.logging;

import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Makes the redacting Logback configuration the default for every Rollingstone service, unless the service names its
 * own {@code logging.config} (which must then use {@code %redactedMsg} and {@code %redactedEx}).
 *
 * <p>Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Redaction".
 */
public class RedactingLoggingDefaults implements EnvironmentPostProcessor, Ordered {

    static final String CONFIG = "classpath:com/rollingstone/audit/logging/rollingstone-logback-spring.xml";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.containsProperty("logging.config")) {
            environment.getPropertySources().addLast(
                    new MapPropertySource("rollingstoneRedactingLogging", Map.of("logging.config", CONFIG)));
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}

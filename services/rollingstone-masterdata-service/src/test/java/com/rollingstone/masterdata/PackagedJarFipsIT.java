package com.rollingstone.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * The packaged service jar ("java -jar target/rollingstone-masterdata-service-*.jar") passes the BC-FIPS module
 * self-check. BC-FIPS must stay a separate jar (target/fips-lib/, on the manifest Class-Path); nested inside the fat
 * jar it fails with "Module checksum failed". Started without a profile and without settings, the service must get
 * past the FIPS check and then refuse to start on the missing database settings. Runs after "package" (Failsafe).
 *
 * <p>Implements: DEV-01; FEDRAMP §7; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §6 AC15.
 */
class PackagedJarFipsIT {

    @Test
    void thePackagedJarPassesTheFipsSelfCheck() throws Exception {
        Path target = Path.of("target");
        Path jar;
        try (var files = Files.list(target)) {
            jar = files.filter(file -> file.getFileName().toString().matches("rollingstone-masterdata-service-.*\\.jar"))
                    .filter(file -> !file.getFileName().toString().endsWith(".original"))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Run 'package' first"));
        }
        assertThat(target.resolve("fips-lib/bc-fips.jar")).exists();

        String java = ProcessHandle.current().info().command().orElse("java");
        ProcessBuilder builder = new ProcessBuilder(List.of(java, "-jar", jar.toString())).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("ROLLINGSTONE_") || name.startsWith("SPRING_"));
        Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("The packaged jar did not exit");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(output).as("BC-FIPS self-check").doesNotContain("Module checksum failed").doesNotContain("FipsOperationError");
        assertThat(output).as("stopped by missing settings, after the FIPS check").contains("Could not resolve placeholder 'ROLLINGSTONE_");
        assertThat(process.exitValue()).isNotZero();
    }
}

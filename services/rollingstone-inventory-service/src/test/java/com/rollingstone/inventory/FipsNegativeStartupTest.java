package com.rollingstone.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * AC9: the inventory service refuses to start when BC-FIPS approved-only mode is switched off (DEV-01; FEDRAMP §7).
 * Forked JVM, because BC-FIPS reads its mode once per JVM.
 */
class FipsNegativeStartupTest {

    @Test
    void theServiceRefusesToStartWhenApprovedOnlyIsDisabled() throws Exception {
        String java = ProcessHandle.current().info().command().orElse("java");
        Process process = new ProcessBuilder(List.of(java, "-Dorg.bouncycastle.fips.approved_only=false", "-cp",
                System.getProperty("java.class.path"), RollingstoneInventoryServiceApplication.class.getName()))
                .redirectErrorStream(true).start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("The service did not exit");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.exitValue()).as(output).isNotZero();
        assertThat(output).contains("FipsModeException").contains("approved-only mode");
    }
}

package com.rollingstone.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.rollingstone.security.fips.FipsSelfCheck;
import com.rollingstone.security.testapp.SecurityTestApplication;

/**
 * Phase 2 AC9: a JVM with approved-only mode switched off refuses to start. Runs in forked JVMs because BC-FIPS reads
 * its mode once per JVM.
 */
class FipsNegativeStartupTest {

    record Result(int exitCode, String output) {
    }

    @Test
    void selfCheckPassesWhenApprovedOnlyIsDefaulted() throws Exception {
        Result result = run(FipsSelfCheck.class.getName(), List.of());
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).contains("approved-only=true");
    }

    @Test
    void selfCheckFailsWhenApprovedOnlyIsDisabled() throws Exception {
        Result result = run(FipsSelfCheck.class.getName(), List.of("-Dorg.bouncycastle.fips.approved_only=false"));
        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.output()).contains("approved-only mode");
    }

    @Test
    void springBootApplicationRefusesToStartWhenApprovedOnlyIsDisabled() throws Exception {
        Result result = run(SecurityTestApplication.class.getName(),
                List.of("-Dorg.bouncycastle.fips.approved_only=false"));
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("FipsModeException").contains("approved-only mode");
    }

    static Result run(String mainClass, List<String> jvmArgs) throws IOException, InterruptedException {
        String java = ProcessHandle.current().info().command().orElse("java");
        List<String> command = new ArrayList<>();
        command.add(java);
        command.addAll(jvmArgs);
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(mainClass);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException(mainClass + " did not finish");
        }
        return new Result(process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }
}

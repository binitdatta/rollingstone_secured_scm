package com.rollingstone.test.logscan;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Captures everything written to stdout/stderr (which is where Logback's console appender writes, after redaction)
 * from the start to the end of a test class, and fails the class if it contains a token or secret.
 *
 * <p>Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Redaction"; Phase 2 AC7.
 */
public class LogLeakCheckExtension implements BeforeAllCallback, AfterAllCallback {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(LogLeakCheckExtension.class);

    @Override
    public void beforeAll(ExtensionContext context) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        System.setOut(new PrintStream(new Tee(originalOut, buffer), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new Tee(originalErr, buffer), true, StandardCharsets.UTF_8));
        context.getStore(NAMESPACE).put("state", new State(buffer, originalOut, originalErr));
    }

    @Override
    public void afterAll(ExtensionContext context) {
        State state = context.getStore(NAMESPACE).remove("state", State.class);
        System.setOut(state.out());
        System.setErr(state.err());
        String output;
        synchronized (state.buffer()) {
            output = state.buffer().toString(StandardCharsets.UTF_8);
        }
        List<String> leaks = LogLeakScanner.findLeaks(output);
        if (!leaks.isEmpty()) {
            throw new AssertionError("Log output contains tokens or secrets (FEDRAMP §10):\n  " + String.join("\n  ", leaks));
        }
    }

    record State(ByteArrayOutputStream buffer, PrintStream out, PrintStream err) {
    }

    private static final class Tee extends OutputStream {

        private final OutputStream original;
        private final ByteArrayOutputStream buffer;

        Tee(OutputStream original, ByteArrayOutputStream buffer) {
            this.original = original;
            this.buffer = buffer;
        }

        @Override
        public void write(int b) {
            synchronized (buffer) {
                buffer.write(b);
            }
            try {
                original.write(b);
            }
            catch (java.io.IOException ignored) {
                // Original stream failures must not hide the capture.
            }
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            synchronized (buffer) {
                buffer.write(bytes, offset, length);
            }
            try {
                original.write(bytes, offset, length);
            }
            catch (java.io.IOException ignored) {
                // Original stream failures must not hide the capture.
            }
        }

        @Override
        public void flush() throws java.io.IOException {
            original.flush();
        }
    }
}

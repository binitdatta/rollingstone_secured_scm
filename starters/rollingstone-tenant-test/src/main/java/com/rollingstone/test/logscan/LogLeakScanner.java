package com.rollingstone.test.logscan;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds token- and secret-shaped strings in log output: JWTs, bearer/DPoP credentials, PEM private keys, and every
 * secret the test kit generated at runtime.
 *
 * <p>Implements: FEDRAMP §10 "Protection" ("Never log raw tokens, passwords or secrets"); docs/plan/PHASE-2-FOUNDATION.md
 * §2.4 "Redaction"; Phase 2 AC7.
 */
public final class LogLeakScanner {

    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("eyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}"),
            Pattern.compile("(?i)\\b(bearer|dpop)\\s+[A-Za-z0-9._~+/-]{20,}=*"),
            Pattern.compile("-----BEGIN (RSA |EC )?PRIVATE KEY-----"),
            Pattern.compile("(?i)client_secret=[^&\\s]{4,}"));

    private static final Set<String> SECRETS = ConcurrentHashMap.newKeySet();

    private LogLeakScanner() {
    }

    public static void registerSecret(String secret) {
        if (secret != null && secret.length() >= 8) {
            SECRETS.add(secret);
        }
    }

    /** @return a description of each leak found, without the leaked value itself */
    public static List<String> findLeaks(String output) {
        List<String> leaks = new ArrayList<>();
        for (Pattern pattern : PATTERNS) {
            Matcher matcher = pattern.matcher(output);
            while (matcher.find()) {
                leaks.add("pattern " + pattern.pattern() + " at offset " + matcher.start() + ": "
                        + context(output, matcher.start()));
            }
        }
        for (String secret : SECRETS) {
            int index = output.indexOf(secret);
            if (index >= 0) {
                leaks.add("generated secret at offset " + index + ": " + context(output, index));
            }
        }
        return leaks;
    }

    private static String context(String output, int index) {
        int start = Math.max(0, index - 60);
        String prefix = output.substring(start, index).replace('\n', ' ');
        return "..." + prefix + "[REDACTED IN REPORT]";
    }
}

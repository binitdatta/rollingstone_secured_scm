package com.rollingstone.audit.logging;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Masks credentials in log text: JWTs, bearer/DPoP credentials, Authorization headers, PEM private keys, and
 * password, secret and client-assertion parameters.
 *
 * <p>Implements: FEDRAMP §10 "Protection"; docs/plan/PHASE-2-FOUNDATION.md §2.4 "Redaction".
 */
public final class Redaction {

    static final String MASK = "[REDACTED]";

    private record Rule(Pattern pattern, String replacement) {
    }

    private static final List<Rule> RULES = List.of(
            new Rule(Pattern.compile("-----BEGIN ([A-Z ]*)PRIVATE KEY-----[\\s\\S]*?(-----END \\1PRIVATE KEY-----|$)"),
                    "[PRIVATE KEY " + MASK + "]"),
            new Rule(Pattern.compile("(?i)(authorization\\s*[:=]\\s*)(\"?)[^\"\\r\\n,}]+"), "$1$2" + MASK),
            new Rule(Pattern.compile("(?i)\\b(bearer|dpop)\\s+[A-Za-z0-9._~+/-]{8,}=*"), "$1 " + MASK),
            new Rule(Pattern.compile("eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]*"), MASK),
            new Rule(Pattern.compile("(?i)\\b(password|passwd|pwd|secret|client_secret|client_assertion|api[_-]?key"
                    + "|access_token|refresh_token|id_token)(\"?\\s*[:=]\\s*\"?)[^\"&\\s,}]+"), "$1$2" + MASK));

    private Redaction() {
    }

    public static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        for (Rule rule : RULES) {
            result = rule.pattern().matcher(result).replaceAll(rule.replacement());
        }
        return result;
    }
}

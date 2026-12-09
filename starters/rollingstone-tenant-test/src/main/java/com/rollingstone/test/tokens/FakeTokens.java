package com.rollingstone.test.tokens;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * JWT-shaped strings for redaction and leak-scan tests. Built at runtime so no token literal is committed (gitleaks,
 * FEDRAMP §13); the signature is not a signature, so the value is useless as a credential.
 *
 * <p>Implements: FEDRAMP §10 "Protection", §13; CLAUDE.md "Test fixtures use obviously fake, generated values".
 */
public final class FakeTokens {

    private FakeTokens() {
    }

    public static String jwtShaped() {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString("{\"sub\":\"fake-test-user\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString("not-a-signature-fake-value".getBytes(StandardCharsets.UTF_8));
    }
}

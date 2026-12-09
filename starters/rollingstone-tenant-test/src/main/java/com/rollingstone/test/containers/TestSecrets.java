package com.rollingstone.test.containers;

import java.security.SecureRandom;

import com.rollingstone.test.logscan.LogLeakScanner;

/**
 * Generates obviously-test, random credentials at runtime (never committed) and registers them with the
 * {@link LogLeakScanner} so any appearance in log output fails the suite (FEDRAMP §9, §10; CLAUDE.md "Test fixtures use
 * obviously fake, generated values").
 */
public final class TestSecrets {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private TestSecrets() {
    }

    /** A random password of at least 20 characters with a recognizable test prefix. */
    public static String password() {
        StringBuilder value = new StringBuilder("test-");
        for (int i = 0; i < 24; i++) {
            value.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        String password = value.toString();
        LogLeakScanner.registerSecret(password);
        return password;
    }
}

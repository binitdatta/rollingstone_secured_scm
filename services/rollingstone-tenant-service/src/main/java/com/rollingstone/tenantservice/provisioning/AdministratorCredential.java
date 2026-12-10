package com.rollingstone.tenantservice.provisioning;

import java.security.SecureRandom;

/**
 * A tenant's first administrator and the one-time temporary password just set. It exists only in memory, for the one
 * response that returns it to the platform operator: it is never stored, logged or audited, and Keycloak requires a
 * new password and a passkey at first sign-in.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 step 4, "POC scope" (first tenant administrator);
 * FEDRAMP §4 "Administration", §7; CLAUDE.md "Never log tokens, passwords, secrets".
 */
public record AdministratorCredential(String username, String temporaryPassword) {

    /** Unambiguous letters and digits; 24 of them is about 140 bits, well over the realm's 14-character minimum. */
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final int LENGTH = 24;

    /** A temporary password from the BC-FIPS DRBG (the default SecureRandom in approved-only mode). */
    static String generatePassword() {
        SecureRandom random = new SecureRandom();
        StringBuilder password = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            password.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return password.toString();
    }

    @Override
    public String toString() {
        return "AdministratorCredential[username=" + username + ", temporaryPassword=<redacted>]";
    }
}

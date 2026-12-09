package com.rollingstone.security.fips;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The sanctioned way for Rollingstone code to hash data: SHA-256/384/512 from the BC-FIPS provider only.
 * ArchUnit forbids direct {@code MessageDigest.getInstance} calls elsewhere, which keeps MD5 and SHA-1 out of
 * Rollingstone code (FEDRAMP §7; CLAUDE.md "No MD5/SHA-1 for security purposes").
 *
 * <p>Implements: FEDRAMP §7; docs/plan/PHASE-2-FOUNDATION.md §1 "ArchUnit rules".
 */
public final class FipsDigests {

    private FipsDigests() {
    }

    public static byte[] sha256(byte[] data) {
        return digest("SHA-256", data);
    }

    public static byte[] sha512(byte[] data) {
        return digest("SHA-512", data);
    }

    private static byte[] digest(String algorithm, byte[] data) {
        try {
            return MessageDigest.getInstance(algorithm, RollingstoneFips.FIPS_PROVIDER).digest(data);
        }
        catch (NoSuchAlgorithmException | java.security.NoSuchProviderException ex) {
            throw new FipsModeException("BC-FIPS does not provide " + algorithm + ": " + ex.getMessage());
        }
    }
}

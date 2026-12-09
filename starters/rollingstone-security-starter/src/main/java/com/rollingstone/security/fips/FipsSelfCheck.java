package com.rollingstone.security.fips;

/**
 * Command-line FIPS self-check, used by the negative startup tests and by operators:
 * exits 0 when BC-FIPS is installed in approved-only mode, 2 otherwise.
 *
 * <p>Implements: DEV-01; FEDRAMP §7; Phase 2 AC9.
 */
public final class FipsSelfCheck {

    private FipsSelfCheck() {
    }

    public static void main(String[] args) {
        try {
            RollingstoneFips.install();
            System.out.println("BC-FIPS " + RollingstoneFips.providerVersion() + " approved-only=" + RollingstoneFips.approvedOnly());
        }
        catch (FipsModeException ex) {
            System.err.println("FIPS self-check failed: " + ex.getMessage());
            System.exit(2);
        }
    }
}

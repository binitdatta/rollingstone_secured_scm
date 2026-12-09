package com.rollingstone.security.fips;

/**
 * Raised when BC-FIPS is not installed in approved-only mode. Services must not start in that state.
 *
 * <p>Implements: DEV-01; FEDRAMP §7.
 */
public class FipsModeException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public FipsModeException(String message) {
        super(message);
    }
}

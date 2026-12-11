package com.rollingstone.access.keycloak;

/**
 * A Keycloak call that failed. The message names the operation and the HTTP status only, never a response body or a
 * token (FEDRAMP §10 "never log tokens").
 *
 * <p>Implements: FEDRAMP §10; DEV-12.
 */
public class KeycloakException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;

    public KeycloakException(String operation, int status) {
        super(operation + " failed with HTTP " + status);
        this.status = status;
    }

    public KeycloakException(String operation, Throwable cause) {
        super(operation + " failed: " + cause.getClass().getSimpleName(), cause);
        this.status = -1;
    }

    public int status() {
        return status;
    }
}

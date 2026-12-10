package com.rollingstone.tenantservice.keycloak;

/**
 * A Keycloak call that did not succeed. The message names the operation and the HTTP status only: never a token, a
 * password or Keycloak's response body (FEDRAMP §5 "sanitized errors", §10).
 *
 * <p>Implements: FEDRAMP §5, §10.
 */
public class KeycloakException extends RuntimeException {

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

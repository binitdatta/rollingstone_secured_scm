package com.rollingstone.security.web;

import java.util.Optional;

import com.rollingstone.security.token.RollingstonePrincipal;

/**
 * A check on the validated caller that runs on every API request, after the token has been validated and before any
 * authorization. A gate refuses a caller whose token is still valid but who must no longer be served, such as a user
 * disabled since the token was issued (ADR-0006 §3: "denied at once on the next request"). A refusal is a 401, audited
 * like any other authentication failure.
 *
 * <p>Gates must be fast and must fail closed: an exception is a refusal.
 *
 * <p>Implements: ADR-0006 §3; WMS §15 "Lifecycle"; FEDRAMP §4 "Account management", §10 "Coverage".
 */
@FunctionalInterface
public interface PrincipalGate {

    /** @return a short reason code (never token contents) if the caller must be refused, else empty */
    Optional<String> refuse(RollingstonePrincipal principal);
}

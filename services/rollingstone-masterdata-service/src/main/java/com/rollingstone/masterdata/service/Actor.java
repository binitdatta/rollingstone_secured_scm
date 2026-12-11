package com.rollingstone.masterdata.service;

import com.rollingstone.security.token.ActorType;

/**
 * Who acts: the subject and actor type from the validated token (DEV-03), recorded as maker or checker (ADR-0006 §5).
 *
 * <p>Implements: ADR-0006 §5; FEDRAMP §10 (subject, actor type), §18 "Execution".
 */
public record Actor(String subject, ActorType type) {
}

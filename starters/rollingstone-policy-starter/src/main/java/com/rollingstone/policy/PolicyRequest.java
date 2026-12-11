package com.rollingstone.policy;

import java.util.Objects;

import com.rollingstone.security.token.RollingstonePrincipal;

/**
 * One authorization question (ADR-0006 §1): may this caller perform this action on this resource?
 *
 * @param principal the validated caller (tenant, subject, actor type, roles)
 * @param resourceType e.g. {@code warehouse}, {@code location}
 * @param resource the resource's scope attributes
 * @param action e.g. {@code read}, {@code update}
 *
 * <p>Implements: ADR-0006 §1, §2.
 */
public record PolicyRequest(RollingstonePrincipal principal, String resourceType, ScopedResource resource,
        String action) {

    public PolicyRequest {
        Objects.requireNonNull(principal, "principal");
        Objects.requireNonNull(resourceType, "resourceType");
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(action, "action");
    }
}

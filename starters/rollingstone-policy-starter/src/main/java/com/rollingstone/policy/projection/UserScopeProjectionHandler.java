package com.rollingstone.policy.projection;

import java.util.Set;

import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.messaging.inbox.DomainEventHandler;
import com.rollingstone.policy.AccessEventPayloads;
import com.rollingstone.policy.UserScopes;
import com.rollingstone.tenant.TenantKey;

/**
 * Applies {@code UserScopeChanged} and {@code UserDisabled} to this service's projection, inside the inbox transaction.
 * Both carry the full state, so both are applied the same way; an older version never replaces a newer one. The
 * messaging starter has already checked the exchange, the publisher ({@code rollingstone-access-service}) and the
 * tenant. A malformed payload throws, so the event is retried and then dead-lettered rather than half applied.
 *
 * <p>Implements: ADR-0006 §3; WMS §17 "Reliability"; FEDRAMP §8 "Messaging".
 */
public class UserScopeProjectionHandler implements DomainEventHandler {

    private final UserScopeProjection projection;

    public UserScopeProjectionHandler(UserScopeProjection projection) {
        this.projection = projection;
    }

    @Override
    public String sourceContext() {
        return AccessEventPayloads.SOURCE_CONTEXT;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(AccessEventPayloads.USER_SCOPE_CHANGED, AccessEventPayloads.USER_DISABLED);
    }

    @Override
    public void handle(TenantKey tenant, EventEnvelope event) {
        if (!AccessEventPayloads.AGGREGATE_TYPE.equals(event.aggregateType())) {
            throw new IllegalArgumentException("Unexpected aggregate type for " + event.eventType());
        }
        UserScopes user = AccessEventPayloads.read(event.aggregateId(), event.aggregateVersion(), event.payload());
        if (AccessEventPayloads.USER_DISABLED.equals(event.eventType()) && !user.disabled()) {
            throw new IllegalArgumentException("UserDisabled with an active status");
        }
        projection.apply(tenant, user);
    }
}

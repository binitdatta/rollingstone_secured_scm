package com.rollingstone.messaging.fixture;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

import com.rollingstone.messaging.EventEnvelope;
import com.rollingstone.messaging.inbox.DomainEventHandler;
import com.rollingstone.messaging.projection.FullStateProjection;
import com.rollingstone.tenant.TenantKey;

/** Fixture consumer of the inventory context: keeps a projection, and fails on purpose for "FixturePoison". */
@Component
public class FixtureHandler implements DomainEventHandler {

    public static final String CHANGED = "FixtureChanged";
    public static final String POISON = "FixturePoison";

    private final FullStateProjection projection;
    private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();

    public FixtureHandler(FullStateProjection projection) {
        this.projection = projection;
    }

    @Override
    public String sourceContext() {
        return "inventory";
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(CHANGED, POISON);
    }

    @Override
    public void handle(TenantKey tenant, EventEnvelope event) {
        calls.computeIfAbsent(event.eventId(), id -> new AtomicInteger()).incrementAndGet();
        if (POISON.equals(event.eventType())) {
            throw new IllegalStateException("fixture handler failure");
        }
        projection.apply(tenant, "fixture_projection", event.aggregateId(), event.aggregateVersion(),
                Map.of("name", event.payload().get("name").asString()));
    }

    public int calls(String eventId) {
        AtomicInteger count = calls.get(eventId);
        return count == null ? 0 : count.get();
    }
}

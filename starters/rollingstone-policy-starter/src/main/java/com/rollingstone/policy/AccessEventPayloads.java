package com.rollingstone.policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * The access context's events (WMS §17 revision R6; ADR-0006 §3): {@code UserScopeChanged} and {@code UserDisabled},
 * aggregate {@code User} keyed by the user's subject, each carrying the full state:
 * <pre>{"subject": "...", "status": "ACTIVE" | "DISABLED", "scopes": [{"facility": "WH1" | "ALL", "zone": null, "owner": null}]}</pre>
 * Written by rollingstone-access-service, read by every service's scope projection.
 *
 * <p>Implements: ADR-0006 §3; WMS §17 revision R6.
 */
public final class AccessEventPayloads {

    public static final String SOURCE_CONTEXT = "access";
    public static final String USER_SCOPE_CHANGED = "UserScopeChanged";
    public static final String USER_DISABLED = "UserDisabled";
    public static final String AGGREGATE_TYPE = "User";

    private AccessEventPayloads() {
    }

    public static Map<String, Object> payload(UserScopes user) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", user.subject());
        payload.put("status", user.status().name());
        payload.put("scopes", grants(user.grants()));
        return payload;
    }

    public static List<Map<String, Object>> grants(List<ScopeGrant> grants) {
        return grants.stream().map(grant -> {
            Map<String, Object> scope = new LinkedHashMap<>();
            scope.put("facility", grant.facility());
            scope.put("zone", grant.zone());
            scope.put("owner", grant.owner());
            return scope;
        }).toList();
    }

    /** Reads a payload; throws {@link IllegalArgumentException} if it is malformed. */
    public static UserScopes read(String aggregateId, long version, JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("No payload");
        }
        String subject = payload.path("subject").asString(null);
        if (subject == null || !subject.equals(aggregateId)) {
            throw new IllegalArgumentException("The payload's subject is not the aggregate ID");
        }
        UserScopes.Status status = UserScopes.Status.valueOf(payload.path("status").asString(""));
        return new UserScopes(subject, status, grants(payload.path("scopes")), version);
    }

    public static List<ScopeGrant> grants(JsonNode scopes) {
        if (!scopes.isArray()) {
            throw new IllegalArgumentException("scopes is not an array");
        }
        List<ScopeGrant> grants = new ArrayList<>();
        for (JsonNode scope : scopes) {
            grants.add(new ScopeGrant(scope.path("facility").asString(null), text(scope.path("zone")),
                    text(scope.path("owner"))));
        }
        return grants;
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : null;
    }
}

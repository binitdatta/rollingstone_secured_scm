package com.rollingstone.access.keycloak;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import com.rollingstone.access.AccessServiceProperties;
import com.rollingstone.security.config.RollingstoneSecurityProperties;
import com.rollingstone.tenant.TenantKey;

/**
 * The Keycloak Admin API of one tenant's realm, as that realm's {@code rollingstone-access-service-client}: its service
 * account holds realm-management {@code view-users} and {@code manage-users} only (template v2; DEV-12 "Prevent"), so it
 * can read and change users and their realm roles, and cannot manage clients, realm settings or another realm. The
 * realm is always the caller's own, {@code rollingstone-<tenant>}, from the validated token (DEV-03). No password ever
 * passes through here.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; DEV-03, DEV-12; WMS §15 "Lifecycle"; FEDRAMP §4.
 */
@Component
public class RealmAdminClient {

    /** The privileged-role marker of the realm template: WebAuthn at sign-in (FEDRAMP §4 "Administration"). */
    public static final String PRIVILEGED_MARKER = "rollingstone-privileged";

    /** Built-in roles that are not part of the Rollingstone role catalog. */
    private static final Set<String> NOT_IN_CATALOG = Set.of("offline_access", "uma_authorization");

    public record User(String id, String username, boolean enabled) {
    }

    public record Role(String name, String description, boolean privileged) {
    }

    private record CachedToken(String value, Instant refreshAfter) {
    }

    private final HttpClient http;
    private final JsonMapper json;
    private final WorkloadTokens tokens;
    private final String keycloakUrl;
    private final String clientId;
    private final Duration timeout;
    private final Map<String, CachedToken> realmTokens = new ConcurrentHashMap<>();
    private final Map<String, String> serviceAccounts = new ConcurrentHashMap<>();

    public RealmAdminClient(WorkloadTokens tokens, JsonMapper json, RollingstoneSecurityProperties security,
            AccessServiceProperties properties) {
        String url = properties.getKeycloakUrl() != null && !properties.getKeycloakUrl().isBlank()
                ? properties.getKeycloakUrl() : security.getKeycloakUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("rollingstone.security.keycloak-url is required");
        }
        this.tokens = tokens;
        this.json = json;
        this.keycloakUrl = url.replaceAll("/+$", "");
        this.clientId = properties.getWorkloadClientId();
        this.timeout = properties.getKeycloakTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** People in the realm (no service accounts), with no personal data beyond the username. */
    public List<User> users(TenantKey tenant, String search, int first, int max) {
        StringBuilder query = new StringBuilder("/users?briefRepresentation=true&first=").append(first)
                .append("&max=").append(max);
        if (search != null && !search.isBlank()) {
            query.append("&search=").append(URLEncoder.encode(search, StandardCharsets.UTF_8));
        }
        HttpResponse<String> response = admin(tenant, "GET", query.toString(), null);
        require(response, 200, "List users");
        List<User> users = new ArrayList<>();
        for (JsonNode user : json.readTree(response.body())) {
            User parsed = user(user);
            if (!parsed.username().startsWith("service-account-")) {
                users.add(parsed);
            }
        }
        return users;
    }

    /** A person in the realm; empty if there is none with this ID (or it is a service account). */
    public Optional<User> user(TenantKey tenant, String userId) {
        HttpResponse<String> response = admin(tenant, "GET", "/users/" + path(userId), null);
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        require(response, 200, "Read user");
        User user = user(json.readTree(response.body()));
        return user.username().startsWith("service-account-") ? Optional.empty() : Optional.of(user);
    }

    /** The realm roles mapped directly to the user. */
    public List<String> realmRoles(TenantKey tenant, String userId) {
        HttpResponse<String> response = admin(tenant, "GET", "/users/" + path(userId) + "/role-mappings/realm", null);
        require(response, 200, "Read role mappings");
        return json.readTree(response.body()).valueStream().map(role -> role.path("name").asString()).toList();
    }

    /**
     * The role catalog: the realm's roles from the template. Read through the realm's own service account (the roles
     * mapped to it plus those still available to it), because reading roles directly needs {@code view-realm}, which
     * this client does not get. That view does not show what a composite role contains, so every composite role
     * counts as privileged, as does the {@code rollingstone-privileged} marker itself: fail safe (ADR-0006 §5).
     */
    public List<Role> roles(TenantKey tenant) {
        String serviceAccount = serviceAccountId(tenant);
        String defaults = "default-roles-" + realm(tenant);
        Map<String, Role> roles = new java.util.TreeMap<>();
        for (JsonNode role : concat(mappings(tenant, serviceAccount, ""), mappings(tenant, serviceAccount, "/available"))) {
            String name = role.path("name").asString();
            if (!NOT_IN_CATALOG.contains(name) && !name.equals(defaults)) {
                roles.put(name, new Role(name, role.path("description").asString(""),
                        PRIVILEGED_MARKER.equals(name) || role.path("composite").asBoolean(true)));
            }
        }
        return List.copyOf(roles.values());
    }

    /** Maps the realm role to the user; nothing to do if it already is. */
    public void grantRealmRole(TenantKey tenant, String userId, String role) {
        Optional<JsonNode> available = named(mappings(tenant, userId, "/available"), role);
        if (available.isPresent()) {
            require(admin(tenant, "POST", "/users/" + path(userId) + "/role-mappings/realm",
                    "[" + json.writeValueAsString(available.get()) + "]"), 204, "Grant role");
        }
    }

    /** Removes the realm role from the user; nothing to do if it is not mapped. */
    public void revokeRealmRole(TenantKey tenant, String userId, String role) {
        Optional<JsonNode> mapped = named(mappings(tenant, userId, ""), role);
        if (mapped.isPresent()) {
            require(admin(tenant, "DELETE", "/users/" + path(userId) + "/role-mappings/realm",
                    "[" + json.writeValueAsString(mapped.get()) + "]"), 204, "Revoke role");
        }
    }

    /**
     * Disables the user and ends every session they have (WMS §15 "Lifecycle"): Keycloak then refuses their sign-in
     * and their refresh tokens. The full representation is sent back, so user-profile validation sees every field.
     */
    public void disableAndSignOut(TenantKey tenant, String userId) {
        HttpResponse<String> current = admin(tenant, "GET", "/users/" + path(userId), null);
        require(current, 200, "Read user");
        ObjectNode user = (ObjectNode) json.readTree(current.body());
        if (user.path("enabled").asBoolean(true)) {
            user.put("enabled", false);
            require(admin(tenant, "PUT", "/users/" + path(userId), json.writeValueAsString(user)), 204, "Disable user");
        }
        require(admin(tenant, "POST", "/users/" + path(userId) + "/logout", null), 204, "End sessions");
    }

    public static String realm(TenantKey tenant) {
        return "rollingstone-" + tenant.value();
    }

    private List<JsonNode> mappings(TenantKey tenant, String userId, String suffix) {
        HttpResponse<String> response = admin(tenant, "GET", "/users/" + path(userId) + "/role-mappings/realm" + suffix,
                null);
        require(response, 200, "Read role mappings");
        return json.readTree(response.body()).valueStream().toList();
    }

    private String serviceAccountId(TenantKey tenant) {
        return serviceAccounts.computeIfAbsent(realm(tenant), realm -> {
            HttpResponse<String> response = admin(tenant, "GET", "/users?exact=true&briefRepresentation=true&username="
                    + path("service-account-" + clientId), null);
            require(response, 200, "Find service account");
            JsonNode users = json.readTree(response.body());
            if (users.isEmpty()) {
                throw new KeycloakException("Find service account", 404);
            }
            return users.get(0).path("id").asString();
        });
    }

    private static Optional<JsonNode> named(List<JsonNode> roles, String name) {
        return roles.stream().filter(role -> name.equals(role.path("name").asString())).findFirst();
    }

    private static List<JsonNode> concat(List<JsonNode> first, List<JsonNode> second) {
        List<JsonNode> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    private User user(JsonNode user) {
        return new User(user.path("id").asString(), user.path("username").asString(),
                user.path("enabled").asBoolean(false));
    }

    private HttpResponse<String> admin(TenantKey tenant, String method, String path, String body) {
        String realm = realm(tenant);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(keycloakUrl + "/admin/realms/" + realm + path))
                .timeout(timeout)
                .header("Authorization", "Bearer " + token(realm))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        String operation = method + " " + path.replaceAll("\\?.*", "");
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KeycloakException(operation, ex);
        }
        catch (java.io.IOException ex) {
            throw new KeycloakException(operation, ex);
        }
    }

    private String token(String realm) {
        CachedToken cached = realmTokens.get(realm);
        if (cached == null || Instant.now().isAfter(cached.refreshAfter())) {
            var token = tokens.clientCredentials(keycloakUrl + "/realms/" + realm + "/protocol/openid-connect/token",
                    clientId);
            Instant expires = token.getExpiresAt() == null ? Instant.now().plusSeconds(60) : token.getExpiresAt();
            cached = new CachedToken(token.getTokenValue(), expires.minusSeconds(30));
            realmTokens.put(realm, cached);
        }
        return cached.value();
    }

    private static String path(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void require(HttpResponse<String> response, int expected, String operation) {
        if (response.statusCode() != expected) {
            throw new KeycloakException(operation, response.statusCode());
        }
    }
}

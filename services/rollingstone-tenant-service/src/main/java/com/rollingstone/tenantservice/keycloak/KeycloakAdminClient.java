package com.rollingstone.tenantservice.keycloak;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import com.rollingstone.security.config.RollingstoneSecurityProperties;
import com.rollingstone.tenantservice.TenantServiceProperties;

/**
 * The Keycloak Admin API, as the master-realm provisioner {@code rollingstone-tenant-provisioner}. Its only master role
 * is {@code create-realm}; Keycloak makes the creator of a realm that realm's administrator and nothing more, so the
 * provisioner can manage the realms it created and cannot see another realm's settings, users or clients (DEV-12).
 * Workload clients are therefore created only from the reviewed template, never by hand.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4, §3.1; DEV-12; FEDRAMP §4 "Administration".
 */
@Component
public class KeycloakAdminClient {

    /** Realm creation, as Keycloak reports it. */
    public enum Created {
        CREATED, ALREADY_EXISTS
    }

    private record CachedToken(String value, Instant refreshAfter) {
    }

    private final HttpClient http;
    private final JsonMapper json;
    private final WorkloadTokens tokens;
    private final String keycloakUrl;
    private final String provisionerClientId;
    private final java.time.Duration timeout;
    private volatile CachedToken adminToken;

    public KeycloakAdminClient(WorkloadTokens tokens, JsonMapper json, RollingstoneSecurityProperties security,
            TenantServiceProperties properties) {
        if (security.getKeycloakUrl() == null || security.getKeycloakUrl().isBlank()) {
            throw new IllegalStateException("rollingstone.security.keycloak-url is required");
        }
        this.tokens = tokens;
        this.json = json;
        this.keycloakUrl = security.getKeycloakUrl().replaceAll("/+$", "");
        this.provisionerClientId = properties.getProvisionerClientId();
        this.timeout = properties.getKeycloakTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public Created createRealm(String realmJson) {
        HttpResponse<String> response = admin("POST", "/admin/realms", realmJson);
        return switch (response.statusCode()) {
            case 201 -> Created.CREATED;
            case 409 -> Created.ALREADY_EXISTS;
            default -> throw new KeycloakException("Create realm", response.statusCode());
        };
    }

    /**
     * The realm as the provisioner sees it: the full representation for realms it created, a minimal summary for any
     * other (no settings, no attributes); empty if there is no such realm.
     */
    public Optional<JsonNode> realm(String realm) {
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm), null);
        return switch (response.statusCode()) {
            case 200 -> Optional.of(json.readTree(response.body()));
            case 404 -> Optional.empty();
            default -> throw new KeycloakException("Read realm", response.statusCode());
        };
    }

    /** @return whether a realm was deleted ({@code false} if there was none) */
    public boolean deleteRealm(String realm) {
        HttpResponse<String> response = admin("DELETE", "/admin/realms/" + path(realm), null);
        return switch (response.statusCode()) {
            case 204 -> true;
            case 404 -> false;
            default -> throw new KeycloakException("Delete realm", response.statusCode());
        };
    }

    public Optional<String> userId(String realm, String username) {
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm) + "/users?exact=true&briefRepresentation=true&username="
                + URLEncoder.encode(username, StandardCharsets.UTF_8), null);
        require(response, 200, "Find user");
        JsonNode users = json.readTree(response.body());
        return users.isArray() && !users.isEmpty() ? Optional.of(users.get(0).get("id").asString()) : Optional.empty();
    }

    /** Creates a user (with no credentials) and returns its ID. */
    public String createUser(String realm, ObjectNode user) {
        HttpResponse<String> response = admin("POST", "/admin/realms/" + path(realm) + "/users", json.writeValueAsString(user));
        require(response, 201, "Create user");
        String location = response.headers().firstValue("Location").orElseThrow(
                () -> new KeycloakException("Create user (no Location)", response.statusCode()));
        return location.substring(location.lastIndexOf('/') + 1);
    }

    public void setRequiredActions(String realm, String userId, List<String> actions) {
        ObjectNode update = json.createObjectNode();
        actions.forEach(update.putArray("requiredActions")::add);
        require(admin("PUT", "/admin/realms/" + path(realm) + "/users/" + path(userId), json.writeValueAsString(update)),
                204, "Update user");
    }

    public List<String> requiredActions(String realm, String userId) {
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm) + "/users/" + path(userId), null);
        require(response, 200, "Read user");
        return json.readTree(response.body()).path("requiredActions").valueStream().map(JsonNode::asString).toList();
    }

    /** Sets a password; with {@code temporary}, Keycloak requires a new one at the next sign-in. The value is never logged. */
    public void resetPassword(String realm, String userId, String password, boolean temporary) {
        ObjectNode credential = json.createObjectNode().put("type", "password").put("value", password)
                .put("temporary", temporary);
        require(admin("PUT", "/admin/realms/" + path(realm) + "/users/" + path(userId) + "/reset-password",
                json.writeValueAsString(credential)), 204, "Set password");
    }

    public void grantRealmRole(String realm, String userId, String role) {
        HttpResponse<String> found = admin("GET", "/admin/realms/" + path(realm) + "/roles/" + path(role), null);
        require(found, 200, "Read role");
        require(admin("POST", "/admin/realms/" + path(realm) + "/users/" + path(userId) + "/role-mappings/realm",
                "[" + found.body() + "]"), 204, "Grant role");
    }

    /** The internal ID of a client, by its client ID. */
    public Optional<String> clientUuid(String realm, String clientId) {
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm) + "/clients?clientId="
                + URLEncoder.encode(clientId, StandardCharsets.UTF_8), null);
        require(response, 200, "Find client");
        JsonNode clients = json.readTree(response.body());
        return clients.isArray() && !clients.isEmpty() ? Optional.of(clients.get(0).get("id").asString()) : Optional.empty();
    }

    /** Names of a client's default client scopes. */
    public List<String> defaultClientScopes(String realm, String clientUuid) {
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm) + "/clients/" + path(clientUuid)
                + "/default-client-scopes", null);
        require(response, 200, "Read default client scopes");
        return json.readTree(response.body()).valueStream().map(scope -> scope.path("name").asString()).toList();
    }

    /** The ID of a realm's client scope with this name, creating it from {@code representation} if it is missing. */
    public String ensureClientScope(String realm, JsonNode representation) {
        String name = representation.path("name").asString();
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm) + "/client-scopes", null);
        require(response, 200, "List client scopes");
        for (JsonNode scope : json.readTree(response.body())) {
            if (name.equals(scope.path("name").asString())) {
                return scope.path("id").asString();
            }
        }
        HttpResponse<String> created = admin("POST", "/admin/realms/" + path(realm) + "/client-scopes",
                json.writeValueAsString(representation));
        require(created, 201, "Create client scope");
        String location = created.headers().firstValue("Location").orElseThrow(
                () -> new KeycloakException("Create client scope (no Location)", created.statusCode()));
        return location.substring(location.lastIndexOf('/') + 1);
    }

    public void addDefaultClientScope(String realm, String clientUuid, String scopeId) {
        require(admin("PUT", "/admin/realms/" + path(realm) + "/clients/" + path(clientUuid) + "/default-client-scopes/"
                + path(scopeId), null), 204, "Add default client scope");
    }

    /** The roles a realm role is composed of (realm and client roles), as Keycloak represents them. */
    public List<JsonNode> roleComposites(String realm, String role) {
        HttpResponse<String> response = admin("GET", "/admin/realms/" + path(realm) + "/roles/" + path(role)
                + "/composites", null);
        require(response, 200, "Read role composites");
        return json.readTree(response.body()).valueStream().toList();
    }

    public void removeRoleComposites(String realm, String role, List<JsonNode> composites) {
        require(admin("DELETE", "/admin/realms/" + path(realm) + "/roles/" + path(role) + "/composites",
                json.writeValueAsString(composites)), 204, "Remove role composites");
    }

    /** An unauthenticated GET of a public document (discovery, JWKS) on the configured Keycloak only. */
    public JsonNode publicDocument(String url) {
        if (!url.startsWith(keycloakUrl + "/realms/")) {
            throw new KeycloakException("Read " + url + " (not on the configured Keycloak)", 0);
        }
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build(),
                "Read public document");
        require(response, 200, "Read public document");
        return json.readTree(response.body());
    }

    public String keycloakUrl() {
        return keycloakUrl;
    }

    private HttpResponse<String> admin(String method, String path, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(keycloakUrl + path)).timeout(timeout)
                .header("Authorization", "Bearer " + provisionerToken())
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return send(request.build(), method + " " + path.replaceAll("\\?.*", ""));
    }

    private String provisionerToken() {
        CachedToken cached = adminToken;
        if (cached == null || Instant.now().isAfter(cached.refreshAfter())) {
            var token = tokens.clientCredentials(keycloakUrl + "/realms/master/protocol/openid-connect/token",
                    provisionerClientId);
            Instant expires = token.getExpiresAt() == null ? Instant.now().plusSeconds(60) : token.getExpiresAt();
            cached = new CachedToken(token.getTokenValue(), expires.minusSeconds(30));
            adminToken = cached;
        }
        return cached.value();
    }

    private HttpResponse<String> send(HttpRequest request, String operation) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KeycloakException(operation, ex);
        }
        catch (java.io.IOException ex) {
            throw new KeycloakException(operation, ex);
        }
    }

    private static void require(HttpResponse<String> response, int expected, String operation) {
        if (response.statusCode() != expected) {
            throw new KeycloakException(operation, response.statusCode());
        }
    }

    private static String path(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }
}

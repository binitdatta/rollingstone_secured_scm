package com.rollingstone.test.containers;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keycloak Admin REST calls for tests. It authenticates either as the container's bootstrap administrator (to set up
 * and inspect, as {@code setup.sh} does) or with a bearer token the caller obtained (to prove what that identity may and
 * may not do). Test-only: services never hold administrator credentials (DEV-12).
 *
 * <p>Implements: DEV-12 "Prevent"; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 "Tests".
 */
public final class KeycloakAdmin {

    private static final JsonMapper JSON = new JsonMapper();

    private final String baseUrl;
    private final String username;
    private final String password;
    private final String bearer;
    private final HttpClient http = HttpClient.newHttpClient();

    /** As the bootstrap administrator of the master realm. */
    public KeycloakAdmin(String baseUrl, String username, String password) {
        this.baseUrl = baseUrl;
        this.username = username;
        this.password = password;
        this.bearer = null;
    }

    private KeycloakAdmin(String baseUrl, String bearer) {
        this.baseUrl = baseUrl;
        this.username = null;
        this.password = null;
        this.bearer = bearer;
    }

    /** As the identity that owns {@code accessToken}. */
    public static KeycloakAdmin withToken(String baseUrl, String accessToken) {
        return new KeycloakAdmin(baseUrl, accessToken);
    }

    /** The test container's bootstrap administrator. */
    public static KeycloakAdmin bootstrapAdmin() {
        return new KeycloakAdmin(RollingstoneKeycloak.baseUrl(), RollingstoneKeycloak.adminUsername(),
                RollingstoneKeycloak.adminPassword());
    }

    public HttpResponse<String> send(String method, String path, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Authorization", "Bearer " + token())
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return send(request.build());
    }

    public JsonNode json(HttpResponse<String> response) {
        require(response, 200);
        return JSON.readTree(response.body());
    }

    public HttpResponse<String> require(HttpResponse<String> response, int status) {
        if (response.statusCode() != status) {
            throw new IllegalStateException("Keycloak Admin API answered " + response.statusCode() + " (expected " + status
                    + "): " + response.body());
        }
        return response;
    }

    private String token() {
        if (bearer != null) {
            return bearer;
        }
        // The master realm's access tokens last 60 seconds: get a fresh one for every call.
        String form = "grant_type=password&client_id=admin-cli&username=" + encode(username) + "&password=" + encode(password);
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl
                + "/realms/master/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build());
        return json(response).get("access_token").asString();
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

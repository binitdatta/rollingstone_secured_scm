package com.rollingstone.tenantservice.access;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.tenantservice.TenantServiceProperties;
import com.rollingstone.tenantservice.provisioning.ProvisioningFailure;

/**
 * Calls rollingstone-access-service as this service's workload client in the tenant's realm (DEV-12): a cross-context
 * write through the owner's API (CLAUDE.md "Data ownership"). The token is never logged.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1 step 6, §3.2; ADR-0006 §4; DEV-12.
 */
@Component
public class AccessServiceClient {

    static final String BOOTSTRAP_PATH = "/v1/access/bootstrap/administrator-scope";

    private final HttpClient http;
    private final JsonMapper json;
    private final String accessUrl;
    private final Duration timeout;
    private final Duration trustWait;

    public AccessServiceClient(JsonMapper json, TenantServiceProperties properties) {
        this.json = json;
        this.accessUrl = properties.getAccessUrl().replaceAll("/+$", "");
        this.timeout = properties.getKeycloakTimeout();
        this.trustWait = properties.getActivationTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /**
     * Asks the access service to give the user scope ALL if they have no scope record yet.
     *
     * @return GRANTED or UNCHANGED
     */
    public String bootstrapAdministrator(String workloadToken, String userId) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(accessUrl + BOOTSTRAP_PATH)).timeout(timeout)
                .header("Authorization", "Bearer " + workloadToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(java.util.Map.of("userId", userId))))
                .build();
        // The access service trusts a new tenant's issuer once it has read TenantActivated: wait for it, briefly.
        Instant giveUp = Instant.now().plus(trustWait);
        while (true) {
            HttpResponse<String> response = send(request);
            if (response.statusCode() == 200) {
                return json.readTree(response.body()).path("result").asString("UNKNOWN");
            }
            if (response.statusCode() != 401 || Instant.now().isAfter(giveUp)) {
                throw new ProvisioningFailure("rollingstone-access-service answered HTTP " + response.statusCode()
                        + " to the administrator scope request");
            }
            pause();
        }
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ProvisioningFailure("Interrupted while calling rollingstone-access-service");
        }
        catch (IOException ex) {
            throw new ProvisioningFailure("rollingstone-access-service is not reachable at " + accessUrl
                    + "; start it, then repeat the request");
        }
    }

    private static void pause() {
        try {
            Thread.sleep(250);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ProvisioningFailure("Interrupted while waiting for rollingstone-access-service");
        }
    }
}

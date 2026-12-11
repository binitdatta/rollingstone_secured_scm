package com.rollingstone.access;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of rollingstone-access-service ({@code rollingstone.access}).
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.2; DEV-12.
 */
@ConfigurationProperties("rollingstone.access")
public class AccessServiceProperties {

    /** This service's workload client in every tenant realm, with realm-management view-users and manage-users (DEV-12). */
    private String workloadClientId = "rollingstone-access-service-client";

    /**
     * The Keycloak whose Admin API this service calls; by default the one whose realms it trusts
     * ({@code rollingstone.security.keycloak-url}). Tests point token validation at a stand-in.
     */
    private String keycloakUrl;

    private Duration keycloakTimeout = Duration.ofSeconds(10);

    /** The most users one list request returns. */
    private int maxPageSize = 100;

    public String getWorkloadClientId() {
        return workloadClientId;
    }

    public void setWorkloadClientId(String workloadClientId) {
        this.workloadClientId = workloadClientId;
    }

    public String getKeycloakUrl() {
        return keycloakUrl;
    }

    public void setKeycloakUrl(String keycloakUrl) {
        this.keycloakUrl = keycloakUrl;
    }

    public Duration getKeycloakTimeout() {
        return keycloakTimeout;
    }

    public void setKeycloakTimeout(Duration keycloakTimeout) {
        this.keycloakTimeout = keycloakTimeout;
    }

    public int getMaxPageSize() {
        return maxPageSize;
    }

    public void setMaxPageSize(int maxPageSize) {
        this.maxPageSize = maxPageSize;
    }
}

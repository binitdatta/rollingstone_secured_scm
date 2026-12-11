package com.rollingstone.tenantservice;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rollingstone.tenant.*}: how tenant realms are provisioned.
 *
 * <p>Implements: docs/plan/PHASE-3A-SAAS-FOUNDATION.md §3.1; DEV-12; WMS §14 "Provisioning".
 */
@ConfigurationProperties("rollingstone.tenant")
public class TenantServiceProperties {

    /** The master-realm client that creates realms (create-realm only; DEV-12). */
    private String provisionerClientId = "rollingstone-tenant-provisioner";

    /** This service's workload client in every tenant realm (DEV-12). */
    private String workloadClientId = "rollingstone-tenant-service-client";

    /**
     * Base URL of rollingstone-access-service, which provisioning asks to give the first administrator scope ALL
     * (ADR-0006 §4). Its port plan is in README "Local ports".
     */
    private String accessUrl = "http://localhost:8094";

    /** Username of a tenant's first administrator. */
    private String administratorUsername = "administrator";

    /** The cell new Standard tenants are placed in (WMS §14 "Cells"). */
    private String cell = "local-1";

    /** How long activation waits for this service's own allowlist to trust the new issuer. */
    private Duration activationTimeout = Duration.ofSeconds(30);

    /** How long one request may hold a provisioning attempt before another may resume it. */
    private Duration lease = Duration.ofMinutes(5);

    /** Connect and read timeout for Keycloak calls. */
    private Duration keycloakTimeout = Duration.ofSeconds(10);

    private final Realm realm = new Realm();

    public String getProvisionerClientId() {
        return provisionerClientId;
    }

    public void setProvisionerClientId(String provisionerClientId) {
        this.provisionerClientId = provisionerClientId;
    }

    public String getWorkloadClientId() {
        return workloadClientId;
    }

    public void setWorkloadClientId(String workloadClientId) {
        this.workloadClientId = workloadClientId;
    }

    public String getAdministratorUsername() {
        return administratorUsername;
    }

    public void setAdministratorUsername(String administratorUsername) {
        this.administratorUsername = administratorUsername;
    }

    public String getCell() {
        return cell;
    }

    public void setCell(String cell) {
        this.cell = cell;
    }

    public Duration getActivationTimeout() {
        return activationTimeout;
    }

    public void setActivationTimeout(Duration activationTimeout) {
        this.activationTimeout = activationTimeout;
    }

    public Duration getLease() {
        return lease;
    }

    public void setLease(Duration lease) {
        this.lease = lease;
    }

    public String getAccessUrl() {
        return accessUrl;
    }

    public void setAccessUrl(String accessUrl) {
        this.accessUrl = accessUrl;
    }

    public Duration getKeycloakTimeout() {
        return keycloakTimeout;
    }

    public void setKeycloakTimeout(Duration keycloakTimeout) {
        this.keycloakTimeout = keycloakTimeout;
    }

    public Realm getRealm() {
        return realm;
    }

    /** What the realm template is rendered with. */
    public static class Realm {

        private List<String> webRedirectUris = new ArrayList<>();

        private List<String> webOrigins = new ArrayList<>();

        private List<String> rfRedirectUris = new ArrayList<>();

        /** Service context to the JWKS URL of its workload key (D7), e.g. {@code tenant}. */
        private Map<String, String> serviceJwksUrls = new LinkedHashMap<>();

        /** 3072 (template) or 4096 (Keycloak before 26.8; decision D6). */
        private int rsaKeySize = 3072;

        public List<String> getWebRedirectUris() {
            return webRedirectUris;
        }

        public void setWebRedirectUris(List<String> webRedirectUris) {
            this.webRedirectUris = webRedirectUris;
        }

        public List<String> getWebOrigins() {
            return webOrigins;
        }

        public void setWebOrigins(List<String> webOrigins) {
            this.webOrigins = webOrigins;
        }

        public List<String> getRfRedirectUris() {
            return rfRedirectUris;
        }

        public void setRfRedirectUris(List<String> rfRedirectUris) {
            this.rfRedirectUris = rfRedirectUris;
        }

        public Map<String, String> getServiceJwksUrls() {
            return serviceJwksUrls;
        }

        public void setServiceJwksUrls(Map<String, String> serviceJwksUrls) {
            this.serviceJwksUrls = serviceJwksUrls;
        }

        public int getRsaKeySize() {
            return rsaKeySize;
        }

        public void setRsaKeySize(int rsaKeySize) {
            this.rsaKeySize = rsaKeySize;
        }
    }
}

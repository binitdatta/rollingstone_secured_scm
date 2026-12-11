package com.rollingstone.security.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rollingstone.security.*} configuration.
 *
 * <p>Implements: DEV-03, DEV-04, DEV-05, DEV-12; FEDRAMP §5; docs/plan/PHASE-2-FOUNDATION.md §2.1.
 */
@ConfigurationProperties("rollingstone.security")
public class RollingstoneSecurityProperties {

    /** Service name recorded in audit events, e.g. {@code rollingstone-inventory-service}. */
    private String serviceName;

    /** The audience client this service accepts tokens for, e.g. {@code rollingstone-inventory-service}. */
    private String audience;

    /** Allowlist of trusted tenant-realm issuers (DEV-03). */
    private List<Issuer> trustedIssuers = new ArrayList<>();

    /**
     * The Keycloak base URL, e.g. {@code http://localhost:8080}. A tenant's only possible issuer is
     * {@code <keycloak-url>/realms/rollingstone-<tenant-key>} (DEV-03); the tenant registry refuses any other.
     */
    private String keycloakUrl;

    /**
     * The platform realm's issuer, {@code <keycloak>/realms/rollingstone-platform} (DEV-12 point 2). Set only in a
     * service with platform endpoints; it is trusted on {@link #platformPaths} and nowhere else.
     */
    private String platformIssuerUri;

    /** The platform endpoints: they accept platform tokens only, and tenant tokens are refused there. */
    private List<String> platformPaths = new ArrayList<>(List.of("/v1/platform/**"));

    /** Clock skew allowed on {@code exp}/{@code nbf}. */
    private Duration clockSkew = Duration.ofSeconds(30);

    /** Require DPoP-bound tokens for this audience (DEV-05; switched on with the RF slice). */
    private boolean requireDpop;

    /**
     * Version of the authorization policy, recorded in audit events (FEDRAMP §10; WMS §15 "Audit"). Each service sets
     * its own; the default names role checks alone. The policy starter appends its evaluator's version (ADR-0006).
     */
    private String policyVersion = "rollingstone-roles-1";

    private Duration jwksConnectTimeout = Duration.ofSeconds(2);

    private Duration jwksReadTimeout = Duration.ofSeconds(3);

    private final Cors cors = new Cors();

    private final Client client = new Client();

    public String getServiceName() {
        return serviceName;
    }

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    public String getAudience() {
        return audience;
    }

    public void setAudience(String audience) {
        this.audience = audience;
    }

    public List<Issuer> getTrustedIssuers() {
        return trustedIssuers;
    }

    public void setTrustedIssuers(List<Issuer> trustedIssuers) {
        this.trustedIssuers = trustedIssuers;
    }

    public String getKeycloakUrl() {
        return keycloakUrl;
    }

    public void setKeycloakUrl(String keycloakUrl) {
        this.keycloakUrl = keycloakUrl;
    }

    public String getPlatformIssuerUri() {
        return platformIssuerUri;
    }

    public void setPlatformIssuerUri(String platformIssuerUri) {
        this.platformIssuerUri = platformIssuerUri;
    }

    public List<String> getPlatformPaths() {
        return platformPaths;
    }

    public void setPlatformPaths(List<String> platformPaths) {
        this.platformPaths = platformPaths;
    }

    public Duration getClockSkew() {
        return clockSkew;
    }

    public void setClockSkew(Duration clockSkew) {
        this.clockSkew = clockSkew;
    }

    public boolean isRequireDpop() {
        return requireDpop;
    }

    public void setRequireDpop(boolean requireDpop) {
        this.requireDpop = requireDpop;
    }

    public String getPolicyVersion() {
        return policyVersion;
    }

    public void setPolicyVersion(String policyVersion) {
        this.policyVersion = policyVersion;
    }

    public Duration getJwksConnectTimeout() {
        return jwksConnectTimeout;
    }

    public void setJwksConnectTimeout(Duration jwksConnectTimeout) {
        this.jwksConnectTimeout = jwksConnectTimeout;
    }

    public Duration getJwksReadTimeout() {
        return jwksReadTimeout;
    }

    public void setJwksReadTimeout(Duration jwksReadTimeout) {
        this.jwksReadTimeout = jwksReadTimeout;
    }

    public Cors getCors() {
        return cors;
    }

    public Client getClient() {
        return client;
    }

    /** One trusted issuer. */
    public static class Issuer {

        private String tenantKey;

        private String issuerUri;

        /** Optional; defaults to Keycloak's {@code <issuer>/protocol/openid-connect/certs}. */
        private String jwksUri;

        public String getTenantKey() {
            return tenantKey;
        }

        public void setTenantKey(String tenantKey) {
            this.tenantKey = tenantKey;
        }

        public String getIssuerUri() {
            return issuerUri;
        }

        public void setIssuerUri(String issuerUri) {
            this.issuerUri = issuerUri;
        }

        public String getJwksUri() {
            return jwksUri;
        }

        public void setJwksUri(String jwksUri) {
            this.jwksUri = jwksUri;
        }
    }

    /** Explicit CORS allowlist (FEDRAMP §5 "Web/API hardening"). Empty means no cross-origin access. */
    public static class Cors {

        private List<String> allowedOrigins = new ArrayList<>();

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }

    /** Outbound machine calls with {@code private_key_jwt} (DEV-04). */
    public static class Client {

        /** PEM (PKCS#8) private key mounted by the secret manager. Never inline in configuration. */
        private Path signingKeyLocation;

        /** Key ID published in the workload's JWKS. */
        private String keyId;

        public Path getSigningKeyLocation() {
            return signingKeyLocation;
        }

        public void setSigningKeyLocation(Path signingKeyLocation) {
            this.signingKeyLocation = signingKeyLocation;
        }

        public String getKeyId() {
            return keyId;
        }

        public void setKeyId(String keyId) {
            this.keyId = keyId;
        }
    }
}

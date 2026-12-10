package com.rollingstone.test.containers;

import java.io.IOException;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import com.rollingstone.keycloak.RealmRenderer;
import com.rollingstone.security.fips.RollingstoneFips;
import com.rollingstone.keycloak.RealmRenderer.WorkloadClient;

/**
 * Keycloak 26 from the pinned image, with the tenant realms rendered from {@code infra/keycloak/realm-template.json}
 * and the {@code rollingstone-platform} realm from {@code infra/keycloak/platform-realm-template.json}, imported at
 * start. Non-FIPS mode (ADR-0001; G21); realms keep strict-mode-compatible settings. Workload-client key pairs are
 * generated per run by BC-FIPS in the test JVM and never written to disk. Service workload clients fetch their keys by
 * JWKS URL from {@link TestJwksServer} (D7), as they do from running services.
 *
 * <p>Production: FIPS strict mode on Java 21 with BC-FIPS, separate federal deployment (DEV-03, G21).
 *
 * <p>Implements: DEV-03, DEV-04, DEV-12; ADR-0001 §6; docs/plan/PHASE-2-FOUNDATION.md §3, §4.1 "Tests";
 * docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4.
 */
public final class RollingstoneKeycloak {

    public static final String WEB_REDIRECT = "http://localhost:4200/callback";
    public static final String WEB_ORIGIN = "http://localhost:4200";
    public static final String RF_REDIRECT = "http://localhost:4201/callback";
    public static final String PLATFORM_CLI_REDIRECT = "http://127.0.0.1:4299/callback";

    /** A generated workload client: its ID, key ID and private key (kept in memory only). */
    public record Workload(String clientId, String keyId, KeyPair keyPair) {
    }

    /** One rendered tenant realm and its generated credentials. */
    public record Realm(String tenantKey, String name, Map<String, String> userPasswords, Map<String, Workload> workloads) {

        public String password(String persona) {
            return userPasswords.get(persona + "." + tenantKey);
        }

        public String username(String persona) {
            return persona + "." + tenantKey;
        }
    }

    /** The default workload clients of a test realm (stand-ins for the calling services; DEV-12). */
    public record WorkloadSpec(String clientId, List<String> scopes, String actorType) {
    }

    /** Services whose workload clients are defined in the realm template and use a JWKS URL (D7). */
    public static final List<String> SERVICE_KEY_CONTEXTS = List.of("tenant", "access");

    /** The provisioner client in the master realm (infra/keycloak/master-provisioner-client.json). */
    public static final String PROVISIONER = "rollingstone-tenant-provisioner";

    public static final List<WorkloadSpec> DEFAULT_WORKLOADS = List.of(
            new WorkloadSpec("rollingstone-inbound-service-client", List.of("inventory.receive"), "service"),
            new WorkloadSpec("rollingstone-wave-planning-service-client", List.of("inventory.reserve", "inventory.read"),
                    "service"),
            new WorkloadSpec("rollingstone-replenishment-agent-client", List.of("inventory.read"), "ai"));

    private static final String ADMIN_PASSWORD = TestSecrets.password();
    private static GenericContainer<?> container;
    private static final Map<String, Realm> REALMS = new LinkedHashMap<>();
    private static final Map<String, Workload> SERVICE_KEYS = new LinkedHashMap<>();
    private static final Map<String, String> SERVICE_JWKS_URLS = new LinkedHashMap<>();
    private static Realm platform;
    private static boolean provisionerCreated;

    static {
        RollingstoneFips.install();
    }

    private RollingstoneKeycloak() {
    }

    /**
     * Starts Keycloak once per JVM with the realms {@code rollingstone-tenant-a}, {@code rollingstone-tenant-b} and
     * {@code rollingstone-platform}.
     */
    public static synchronized GenericContainer<?> container() {
        if (container == null) {
            String template = readTemplate("infra/keycloak/realm-template.json");
            for (String context : SERVICE_KEY_CONTEXTS) {
                String keyId = "rollingstone-" + context + "-service-1";
                KeyPair pair = rsaKeyPair();
                SERVICE_KEYS.put(context, new Workload("rollingstone-" + context + "-service-client", keyId, pair));
                SERVICE_JWKS_URLS.put(context, TestJwksServer.publish(context, keyId, pair));
            }
            GenericContainer<?> keycloak = new GenericContainer<>(image())
                    .withExposedPorts(8080, 9000)
                    .withExtraHost(TestJwksServer.CONTAINER_HOST, "host-gateway")
                    .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "rollingstone-test-admin")
                    .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
                    .withEnv("KC_HEALTH_ENABLED", "true")
                    .withEnv("KC_LOG_LEVEL", "INFO")
                    .withCommand("start-dev", "--import-realm")
                    .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(4)));
            for (String tenant : List.of("tenant-a", "tenant-b")) {
                Map<String, Workload> workloads = new LinkedHashMap<>();
                SERVICE_KEYS.values().forEach(key -> workloads.put(key.clientId(), key));
                List<WorkloadClient> clients = new ArrayList<>();
                for (WorkloadSpec spec : DEFAULT_WORKLOADS) {
                    KeyPair pair = rsaKeyPair();
                    String keyId = spec.clientId() + "-" + tenant + "-1";
                    workloads.put(spec.clientId(), new Workload(spec.clientId(), keyId, pair));
                    clients.add(new WorkloadClient(spec.clientId(), (RSAPublicKey) pair.getPublic(), keyId, spec.scopes(),
                            spec.actorType()));
                }
                RealmRenderer.Rendered rendered = RealmRenderer.render(template, tenant, List.of(WEB_REDIRECT),
                        List.of(WEB_ORIGIN), List.of(RF_REDIRECT), SERVICE_JWKS_URLS, clients, RealmRenderer.TEST_USERS);
                rendered.userPasswords().values().forEach(com.rollingstone.test.logscan.LogLeakScanner::registerSecret);
                keycloak.withCopyToContainer(Transferable.of(adaptRealm(rendered.realmJson())),
                        "/opt/keycloak/data/import/" + rendered.realmName() + ".json");
                REALMS.put(tenant, new Realm(tenant, rendered.realmName(), rendered.userPasswords(), workloads));
            }
            RealmRenderer.Rendered rendered = RealmRenderer.renderPlatform(
                    readTemplate("infra/keycloak/platform-realm-template.json"), List.of(PLATFORM_CLI_REDIRECT),
                    RealmRenderer.PLATFORM_TEST_USERS);
            rendered.userPasswords().values().forEach(com.rollingstone.test.logscan.LogLeakScanner::registerSecret);
            keycloak.withCopyToContainer(Transferable.of(adaptRealm(rendered.realmJson())),
                    "/opt/keycloak/data/import/" + rendered.realmName() + ".json");
            platform = new Realm("platform", rendered.realmName(), rendered.userPasswords(), Map.of());
            if (Boolean.getBoolean("rollingstone.test.keycloak-log")) {
                // Opt-in diagnostics: -Drollingstone.test.keycloak-log=true writes the container log to
                // target/keycloak-container.log, with debug logging for Keycloak's services (synthetic data only).
                java.nio.file.Path log = java.nio.file.Path.of("target", "keycloak-container.log");
                keycloak.withEnv("KC_LOG_LEVEL", "INFO,org.keycloak.services:debug,org.keycloak.authentication:debug")
                        .withLogConsumer(frame -> {
                            try {
                                Files.writeString(log, frame.getUtf8String(), java.nio.file.StandardOpenOption.CREATE,
                                        java.nio.file.StandardOpenOption.APPEND);
                            }
                            catch (IOException ex) {
                                throw new IllegalStateException(ex);
                            }
                        });
            }
            keycloak.start();
            container = keycloak;
        }
        return container;
    }

    /**
     * The pinned image, unless {@code -Drollingstone.test.keycloak-image=...} names another release for a one-off
     * compatibility run (for example a developer's own Keycloak version, D6). CI always uses the pinned image.
     */
    static org.testcontainers.utility.DockerImageName image() {
        String override = System.getProperty("rollingstone.test.keycloak-image");
        return override == null || override.isBlank() ? PinnedImages.keycloak()
                : org.testcontainers.utility.DockerImageName.parse(override).asCompatibleSubstituteFor("quay.io/keycloak/keycloak");
    }

    /**
     * A rendered realm as this Keycloak accepts it: unchanged, or with an RSA 4096 realm key when
     * {@code -Drollingstone.test.realm-rsa-key-size=4096} is set for releases that reject the template's 3072 (the same
     * override as {@code setup.sh}; never weaker than the template).
     */
    public static String adaptRealm(String realmJson) {
        String size = System.getProperty("rollingstone.test.realm-rsa-key-size");
        if (size == null || size.isBlank()) {
            return realmJson;
        }
        if (!"4096".equals(size)) {
            throw new IllegalArgumentException("rollingstone.test.realm-rsa-key-size may only be 4096");
        }
        return realmJson.replaceAll("\"keySize\"\\s*:\\s*\\[\\s*\"3072\"\\s*]", "\"keySize\": [\"4096\"]");
    }

    public static Realm realm(String tenantKey) {
        container();
        return REALMS.get(tenantKey);
    }

    /** The {@code rollingstone-platform} realm (DEV-12 point 2); its personas are {@code <persona>.platform}. */
    public static Realm platform() {
        container();
        return platform;
    }

    /** The key of a service whose workload clients use a JWKS URL (see {@link #SERVICE_KEY_CONTEXTS}). */
    public static Workload serviceKey(String context) {
        container();
        return SERVICE_KEYS.get(context);
    }

    /** The JWKS URL of a service key, as the Keycloak container reaches it. */
    public static Map<String, String> serviceJwksUrls() {
        container();
        return Map.copyOf(SERVICE_JWKS_URLS);
    }

    /**
     * Creates the master-realm provisioner client once, from {@code infra/keycloak/master-provisioner-client.json},
     * the way {@code infra/local/native/setup.sh platform} does: JWKS URL of the tenant service, and the master realm
     * role {@code create-realm} for its service account, nothing else (its default roles are removed). Returns its credentials (the tenant service key).
     */
    public static synchronized Workload provisioner() {
        container();
        if (!provisionerCreated) {
            String client = readTemplate("infra/keycloak/master-provisioner-client.json")
                    .replace("${JWKS_URL_TENANT}", SERVICE_JWKS_URLS.get("tenant"));
            KeycloakAdmin admin = new KeycloakAdmin(baseUrl(), adminUsername(), adminPassword());
            admin.require(admin.send("POST", "/admin/realms/master/clients", client), 201);
            String serviceAccount = admin.json(admin.send("GET", "/admin/realms/master/users?exact=true&username="
                    + "service-account-" + PROVISIONER, null)).get(0).get("id").asString();
            String role = admin.send("GET", "/admin/realms/master/roles/create-realm", null).body();
            admin.require(admin.send("POST", "/admin/realms/master/users/" + serviceAccount + "/role-mappings/realm",
                    "[" + role + "]"), 204);
            // Not even the master realm's default roles (offline_access, uma_authorization).
            String defaults = admin.send("GET", "/admin/realms/master/roles/default-roles-master", null).body();
            admin.require(admin.send("DELETE", "/admin/realms/master/users/" + serviceAccount + "/role-mappings/realm",
                    "[" + defaults + "]"), 204);
            provisionerCreated = true;
        }
        Workload tenantKey = SERVICE_KEYS.get("tenant");
        return new Workload(PROVISIONER, tenantKey.keyId(), tenantKey.keyPair());
    }

    public static String baseUrl() {
        GenericContainer<?> keycloak = container();
        return "http://" + keycloak.getHost() + ":" + keycloak.getMappedPort(8080);
    }

    public static String issuer(String tenantKey) {
        return baseUrl() + "/realms/rollingstone-" + tenantKey;
    }

    public static String adminUsername() {
        return "rollingstone-test-admin";
    }

    public static String adminPassword() {
        return ADMIN_PASSWORD;
    }

    static KeyPair rsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", RollingstoneFips.FIPS_PROVIDER);
            generator.initialize(3072);
            return generator.generateKeyPair();
        }
        catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String readTemplate(String path) {
        try {
            return Files.readString(RepositoryRoot.resolve(path));
        }
        catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + path, ex);
        }
    }
}

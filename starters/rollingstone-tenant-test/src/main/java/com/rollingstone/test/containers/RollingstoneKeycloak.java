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
 * and imported at start. Non-FIPS mode (ADR-0001; G21); realms keep strict-mode-compatible settings. Workload-client
 * key pairs are generated per run by BC-FIPS in the test JVM and never written to disk.
 *
 * <p>Production: FIPS strict mode on Java 21 with BC-FIPS, separate federal deployment (DEV-03, G21).
 *
 * <p>Implements: DEV-03, DEV-04, DEV-12; ADR-0001 §6; docs/plan/PHASE-2-FOUNDATION.md §3, §4.1 "Tests".
 */
public final class RollingstoneKeycloak {

    public static final String WEB_REDIRECT = "http://localhost:4200/callback";
    public static final String WEB_ORIGIN = "http://localhost:4200";
    public static final String RF_REDIRECT = "http://localhost:4201/callback";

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

    public static final List<WorkloadSpec> DEFAULT_WORKLOADS = List.of(
            new WorkloadSpec("rollingstone-inbound-service-client", List.of("inventory.receive"), "service"),
            new WorkloadSpec("rollingstone-wave-planning-service-client", List.of("inventory.reserve", "inventory.read"),
                    "service"),
            new WorkloadSpec("rollingstone-replenishment-agent-client", List.of("inventory.read"), "ai"));

    private static final String ADMIN_PASSWORD = TestSecrets.password();
    private static GenericContainer<?> container;
    private static final Map<String, Realm> REALMS = new LinkedHashMap<>();

    static {
        RollingstoneFips.install();
    }

    private RollingstoneKeycloak() {
    }

    /** Starts Keycloak once per JVM with the realms {@code rollingstone-tenant-a} and {@code rollingstone-tenant-b}. */
    public static synchronized GenericContainer<?> container() {
        if (container == null) {
            String template = readTemplate();
            GenericContainer<?> keycloak = new GenericContainer<>(PinnedImages.keycloak())
                    .withExposedPorts(8080, 9000)
                    .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "rollingstone-test-admin")
                    .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
                    .withEnv("KC_HEALTH_ENABLED", "true")
                    .withEnv("KC_LOG_LEVEL", "INFO")
                    .withCommand("start-dev", "--import-realm")
                    .waitingFor(Wait.forHttp("/health/ready").forPort(9000).withStartupTimeout(Duration.ofMinutes(4)));
            for (String tenant : List.of("tenant-a", "tenant-b")) {
                Map<String, Workload> workloads = new LinkedHashMap<>();
                List<WorkloadClient> clients = new ArrayList<>();
                for (WorkloadSpec spec : DEFAULT_WORKLOADS) {
                    KeyPair pair = rsaKeyPair();
                    String keyId = spec.clientId() + "-" + tenant + "-1";
                    workloads.put(spec.clientId(), new Workload(spec.clientId(), keyId, pair));
                    clients.add(new WorkloadClient(spec.clientId(), (RSAPublicKey) pair.getPublic(), keyId, spec.scopes(),
                            spec.actorType()));
                }
                RealmRenderer.Rendered rendered = RealmRenderer.render(template, tenant, List.of(WEB_REDIRECT),
                        List.of(WEB_ORIGIN), List.of(RF_REDIRECT), clients, RealmRenderer.TEST_USERS);
                rendered.userPasswords().values().forEach(com.rollingstone.test.logscan.LogLeakScanner::registerSecret);
                keycloak.withCopyToContainer(Transferable.of(rendered.realmJson()),
                        "/opt/keycloak/data/import/" + rendered.realmName() + ".json");
                REALMS.put(tenant, new Realm(tenant, rendered.realmName(), rendered.userPasswords(), workloads));
            }
            keycloak.start();
            container = keycloak;
        }
        return container;
    }

    public static Realm realm(String tenantKey) {
        container();
        return REALMS.get(tenantKey);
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

    private static String readTemplate() {
        try {
            return Files.readString(RepositoryRoot.resolve("infra/keycloak/realm-template.json"));
        }
        catch (IOException ex) {
            throw new IllegalStateException("Cannot read the realm template", ex);
        }
    }
}

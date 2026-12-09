package com.rollingstone.keycloak;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Renders {@code infra/keycloak/realm-template.json} into a concrete {@code rollingstone-<tenant-key>} realm for the
 * local stack and tests. JDK only, so it runs as {@code java RealmRenderer.java ...} before anything is built.
 *
 * <p>Workload clients (DEV-12) are generated here from public keys only; private keys never enter the realm. Test
 * users get random passwords, written to a git-ignored credentials file. Production: rollingstone-tenant-service
 * provisions realms through the Admin API from the same template (Phase 3+; WMS §14 "Provisioning").
 *
 * <p>Implements: DEV-03, DEV-04, DEV-12; FEDRAMP §4, §9; WMS §14 "Provisioning"; docs/plan/PHASE-2-FOUNDATION.md §3.2,
 * §4.1 "Credentials".
 */
public final class RealmRenderer {

    static final Pattern TENANT_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");
    static final Pattern CLIENT_ID = Pattern.compile("rollingstone-[a-z0-9-]+-client");
    static final Pattern SCOPE = Pattern.compile("[a-z]+\\.[a-z]+");
    private static final String GENERATED_CHARACTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    /** A {@code rollingstone-<service>-client} workload client in a tenant realm (DEV-12). */
    public record WorkloadClient(String clientId, RSAPublicKey publicKey, String keyId, List<String> scopes,
            String actorType) {

        public WorkloadClient {
            if (!CLIENT_ID.matcher(clientId).matches()) {
                throw new IllegalArgumentException("Workload client IDs are rollingstone-<service>-client: " + clientId);
            }
            if (publicKey.getModulus().bitLength() < 2048) {
                throw new IllegalArgumentException("RSA keys must be at least 2048 bits (FEDRAMP §7)");
            }
            if (!List.of("service", "ai").contains(actorType)) {
                throw new IllegalArgumentException("actor_type of a workload client is service or ai");
            }
            scopes.forEach(scope -> {
                if (!SCOPE.matcher(scope).matches()) {
                    throw new IllegalArgumentException("Unexpected scope " + scope);
                }
            });
            scopes = List.copyOf(scopes);
        }
    }

    /** A synthetic test persona. */
    public record TestUser(String persona, List<String> roles) {
    }

    /** The personas created in local and test realms. */
    public static final List<TestUser> TEST_USERS = List.of(
            new TestUser("controller", List.of("inventory-controller")),
            new TestUser("supervisor", List.of("inbound-supervisor")),
            new TestUser("picker", List.of("picker")),
            new TestUser("lockout", List.of("picker")),
            new TestUser("admin", List.of("tenant-administrator")));

    /** @param realmJson the realm; @param userPasswords username to generated password */
    public record Rendered(String realmName, String realmJson, Map<String, String> userPasswords) {
    }

    private RealmRenderer() {
    }

    public static Rendered render(String template, String tenantKey, List<String> webRedirectUris, List<String> webOrigins,
            List<String> rfRedirectUris, List<WorkloadClient> clients, List<TestUser> users) {
        if (!TENANT_KEY.matcher(tenantKey).matches()) {
            throw new IllegalArgumentException("Invalid tenant key " + tenantKey);
        }
        Map<String, String> passwords = new LinkedHashMap<>();
        List<String> userJson = new ArrayList<>();
        for (TestUser user : users) {
            String username = user.persona() + "." + tenantKey;
            String password = password();
            passwords.put(username, password);
            userJson.add(userJson(username, user, tenantKey, password));
        }
        StringBuilder workloads = new StringBuilder();
        for (WorkloadClient client : clients) {
            workloads.append(",\n    ").append(clientJson(client));
        }
        String realm = template
                .replace("${WEB_REDIRECT_URIS}", array(webRedirectUris))
                .replace("${WEB_ORIGINS}", array(webOrigins))
                .replace("${RF_REDIRECT_URIS}", array(rfRedirectUris))
                .replace("${WORKLOAD_CLIENTS}", workloads.toString())
                .replace("${USERS}", "[\n    " + String.join(",\n    ", userJson) + "\n  ]")
                .replace("${TENANT_KEY}", tenantKey);
        if (realm.contains("${")) {
            throw new IllegalStateException("Unrendered placeholder in realm template");
        }
        return new Rendered("rollingstone-" + tenantKey, realm, passwords);
    }

    static String clientJson(WorkloadClient client) {
        String jwks = "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":" + string(client.keyId())
                + ",\"n\":\"" + base64Url(client.publicKey().getModulus()) + "\",\"e\":\""
                + base64Url(client.publicKey().getPublicExponent()) + "\"}]}";
        List<String> scopes = new ArrayList<>(List.of("basic", "acr", "roles", "rollingstone-tenant"));
        scopes.addAll(client.scopes());
        return """
                {
                      "clientId": %s,
                      "name": "Workload client generated from the realm template (DEV-12)",
                      "enabled": true,
                      "protocol": "openid-connect",
                      "publicClient": false,
                      "bearerOnly": false,
                      "clientAuthenticatorType": "client-jwt",
                      "standardFlowEnabled": false,
                      "implicitFlowEnabled": false,
                      "directAccessGrantsEnabled": false,
                      "serviceAccountsEnabled": true,
                      "fullScopeAllowed": false,
                      "redirectUris": [],
                      "webOrigins": [],
                      "attributes": {
                        "use.jwks.url": "false",
                        "use.jwks.string": "true",
                        "jwks.string": %s,
                        "token.endpoint.auth.signing.alg": "RS256",
                        "client_credentials.use_refresh_token": "false",
                        "rollingstone.actor-type": %s
                      },
                      "protocolMappers": [
                        { "name": "actor_type", "protocol": "openid-connect", "protocolMapper": "oidc-hardcoded-claim-mapper", "consentRequired": false,
                          "config": { "claim.name": "actor_type", "claim.value": %s, "jsonType.label": "String",
                                      "access.token.claim": "true", "id.token.claim": "false", "introspection.token.claim": "true", "userinfo.token.claim": "false" } }
                      ],
                      "defaultClientScopes": %s,
                      "optionalClientScopes": []
                    }""".formatted(string(client.clientId()), string(jwks), string(client.actorType()),
                string(client.actorType()), array(scopes));
    }

    static String userJson(String username, TestUser user, String tenantKey, String password) {
        String persona = user.persona();
        return """
                { "username": %s, "enabled": true, "email": %s, "emailVerified": true,
                      "firstName": "Test", "lastName": %s,
                      "credentials": [ { "type": "password", "value": %s, "temporary": false } ],
                      "realmRoles": %s, "requiredActions": [] }""".formatted(string(username),
                string(persona + "@" + tenantKey + ".rollingstone.test"),
                string(Character.toUpperCase(persona.charAt(0)) + persona.substring(1)), string(password),
                array(user.roles()));
    }

    static String password() {
        SecureRandom random = new SecureRandom();
        StringBuilder value = new StringBuilder("test-");
        for (int i = 0; i < 24; i++) {
            value.append(GENERATED_CHARACTERS.charAt(random.nextInt(GENERATED_CHARACTERS.length())));
        }
        return value.toString();
    }

    static String array(List<String> values) {
        List<String> quoted = new ArrayList<>();
        values.forEach(value -> quoted.add(string(value)));
        return "[" + String.join(", ", quoted) + "]";
    }

    static String string(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    }
                    else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    static String base64Url(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            bytes = trimmed;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Reads the public half of a PKCS#8 PEM RSA private key (as written by bootstrap.sh). */
    public static RSAPublicKey publicKeyOf(Path privateKeyPem) throws IOException, GeneralSecurityException {
        String pem = Files.readString(privateKeyPem, StandardCharsets.US_ASCII);
        String base64 = pem.replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        KeyFactory factory = KeyFactory.getInstance("RSA");
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        return (RSAPublicKey) factory.generatePublic(new RSAPublicKeySpec(key.getModulus(), key.getPublicExponent()));
    }

    /**
     * Usage: {@code java RealmRenderer.java --template T --tenant K --out FILE --credentials-out FILE
     * [--web-redirect URI]... [--web-origin ORIGIN]... [--rf-redirect URI]...
     * [--workload-client CLIENT_ID=PRIVATE_KEY_PEM=KEY_ID=scope1,scope2[=ai]]...}
     */
    public static void main(String[] args) throws Exception {
        Map<String, List<String>> options = new LinkedHashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                throw new IllegalArgumentException("Unexpected argument " + args[i]);
            }
            options.computeIfAbsent(args[i].substring(2), key -> new ArrayList<>()).add(args[i + 1]);
        }
        List<WorkloadClient> clients = new ArrayList<>();
        for (String spec : options.getOrDefault("workload-client", List.of())) {
            String[] parts = spec.split("=");
            clients.add(new WorkloadClient(parts[0], publicKeyOf(Path.of(parts[1])), parts[2], List.of(parts[3].split(",")),
                    parts.length > 4 ? parts[4] : "service"));
        }
        Rendered rendered = render(Files.readString(Path.of(single(options, "template"))), single(options, "tenant"),
                options.getOrDefault("web-redirect", List.of()), options.getOrDefault("web-origin", List.of()),
                options.getOrDefault("rf-redirect", List.of()), clients, TEST_USERS);
        Path out = Path.of(single(options, "out"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        writePrivate(out, rendered.realmJson());
        StringBuilder credentials = new StringBuilder("# Generated by RealmRenderer for " + rendered.realmName()
                + ". Synthetic test users only. Git-ignored; never commit.\n");
        rendered.userPasswords().forEach((user, password) -> credentials.append(user).append('=').append(password).append('\n'));
        writePrivate(Path.of(single(options, "credentials-out")), credentials.toString());
        System.out.println("Rendered " + rendered.realmName() + " with " + clients.size() + " workload client(s) and "
                + rendered.userPasswords().size() + " test user(s)");
    }

    private static void writePrivate(Path path, String content) throws IOException {
        Files.writeString(path, content, StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        }
        catch (UnsupportedOperationException ignored) {
            // Non-POSIX file systems: rely on the git-ignored location.
        }
    }

    private static String single(Map<String, List<String>> options, String name) {
        List<String> values = options.get(name);
        if (values == null || values.size() != 1) {
            throw new IllegalArgumentException("Exactly one --" + name + " is required");
        }
        return values.get(0);
    }
}

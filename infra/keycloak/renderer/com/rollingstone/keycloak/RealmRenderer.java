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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders {@code infra/keycloak/realm-template.json} into a concrete {@code rollingstone-<tenant-key>} realm, and
 * {@code infra/keycloak/platform-realm-template.json} into the tenant-less {@code rollingstone-platform} realm (DEV-12
 * point 2), for the local stack, tests and {@code rollingstone-tenant-service} provisioning. JDK only, so it also runs as
 * {@code java RealmRenderer.java ...} before anything is built.
 *
 * <p>Workload clients of real services are defined in the template and reference their service's JWKS URL
 * ({@code ${JWKS_URL_<CONTEXT>}}; D7), so a realm holds no key material at all. Stand-in clients for services that do
 * not exist yet are added here from public keys only. Private keys never enter a realm. Test users get random passwords,
 * written to a git-ignored credentials file.
 *
 * <p>Implements: DEV-03, DEV-04, DEV-12; FEDRAMP §4, §9; WMS §14 "Provisioning"; docs/plan/PHASE-2-FOUNDATION.md §3.2,
 * §4.1 "Credentials"; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4.
 */
public final class RealmRenderer {

    static final Pattern TENANT_KEY = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");
    static final Pattern CLIENT_ID = Pattern.compile("rollingstone-[a-z0-9-]+-client");
    static final Pattern SCOPE = Pattern.compile("[a-z]+\\.[a-z]+");
    static final Pattern JWKS_URL_PLACEHOLDER = Pattern.compile("\\$\\{JWKS_URL_([A-Z]+)}");
    static final Pattern JWKS_URL = Pattern.compile("https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?/[A-Za-z0-9/._-]*");
    /** Tenant keys that would collide with a platform realm name (DEV-12 point 2). */
    public static final Set<String> RESERVED_TENANT_KEYS = Set.of("platform");
    public static final String PLATFORM_REALM = "rollingstone-platform";
    private static final String GENERATED_CHARACTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    /** A password this renderer generated earlier; anything else in a credentials file is replaced, never trusted. */
    public static final Pattern KEPT_PASSWORD = Pattern.compile("test-[" + GENERATED_CHARACTERS + "]{24}");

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

    /** The personas created in the local and test platform realm. */
    public static final List<TestUser> PLATFORM_TEST_USERS = List.of(new TestUser("operator", List.of("platform-operator")));

    /** The personas created in local and test realms. */
    public static final List<TestUser> TEST_USERS = List.of(
            new TestUser("controller", List.of("inventory-controller")),
            new TestUser("supervisor", List.of("inbound-supervisor")),
            new TestUser("picker", List.of("picker")),
            new TestUser("lockout", List.of("picker")),
            new TestUser("admin", List.of("tenant-administrator")),
            new TestUser("maintainer", List.of("master-data-maintainer")),
            new TestUser("approver", List.of("master-data-approver")));

    /** @param realmJson the realm; @param userPasswords username to generated password */
    public record Rendered(String realmName, String realmJson, Map<String, String> userPasswords) {
    }

    private RealmRenderer() {
    }

    /**
     * Renders a tenant realm.
     *
     * @param serviceJwksUrls context (e.g. {@code tenant}) to the JWKS URL of that service's workload key, for every
     *        {@code ${JWKS_URL_<CONTEXT>}} in the template
     * @param clients stand-in workload clients with inline public keys, for services that do not exist yet
     */
    public static Rendered render(String template, String tenantKey, List<String> webRedirectUris, List<String> webOrigins,
            List<String> rfRedirectUris, Map<String, String> serviceJwksUrls, List<WorkloadClient> clients,
            List<TestUser> users) {
        return render(template, tenantKey, webRedirectUris, webOrigins, rfRedirectUris, serviceJwksUrls, clients, users,
                Map.of());
    }

    /**
     * As above, keeping the given passwords (username to password) of users rendered before, so that rendering again
     * never leaves a credentials file that disagrees with the users already in Keycloak. New users get new passwords.
     */
    public static Rendered render(String template, String tenantKey, List<String> webRedirectUris, List<String> webOrigins,
            List<String> rfRedirectUris, Map<String, String> serviceJwksUrls, List<WorkloadClient> clients,
            List<TestUser> users, Map<String, String> existingPasswords) {
        requireTenantKey(tenantKey);
        Map<String, String> passwords = new LinkedHashMap<>();
        List<String> userJson = users(users, tenantKey, passwords, existingPasswords);
        StringBuilder workloads = new StringBuilder();
        for (WorkloadClient client : clients) {
            workloads.append(",\n    ").append(clientJson(client));
        }
        StringBuilder testUsers = new StringBuilder();
        userJson.forEach(user -> testUsers.append(",\n    ").append(user));
        String realm = jwksUrls(template, serviceJwksUrls)
                .replace("${WEB_REDIRECT_URIS}", array(webRedirectUris))
                .replace("${WEB_ORIGINS}", array(webOrigins))
                .replace("${RF_REDIRECT_URIS}", array(rfRedirectUris))
                .replace("${WORKLOAD_CLIENTS}", workloads.toString())
                .replace("${USERS}", testUsers.toString())
                .replace("${TENANT_KEY}", tenantKey);
        return new Rendered("rollingstone-" + tenantKey, checked(realm), passwords);
    }

    /** Renders the tenant-less {@code rollingstone-platform} realm (DEV-12 point 2). */
    public static Rendered renderPlatform(String template, List<String> cliRedirectUris, List<TestUser> users) {
        return renderPlatform(template, cliRedirectUris, users, Map.of());
    }

    /** As above, keeping the given passwords of users rendered before. */
    public static Rendered renderPlatform(String template, List<String> cliRedirectUris, List<TestUser> users,
            Map<String, String> existingPasswords) {
        Map<String, String> passwords = new LinkedHashMap<>();
        List<String> userJson = users(users, "platform", passwords, existingPasswords);
        String realm = template
                .replace("${CLI_REDIRECT_URIS}", array(cliRedirectUris))
                .replace("${USERS_ARRAY}", "[\n    " + String.join(",\n    ", userJson) + "\n  ]");
        return new Rendered(PLATFORM_REALM, checked(realm), passwords);
    }

    /**
     * The realm's RSA signing key size. 3072 is the template's size (FEDRAMP §7); 4096 is accepted for Keycloak releases
     * before 26.8, which refuse 3072 (Phase 3a decision D6). Nothing else is.
     */
    public static String withRealmKeySize(String realmJson, int bits) {
        if (bits == 3072) {
            return realmJson;
        }
        if (bits != 4096) {
            throw new IllegalArgumentException("The realm RSA key size is 3072 or 4096, not " + bits);
        }
        String adapted = realmJson.replaceAll("\"keySize\"\\s*:\\s*\\[\\s*\"3072\"\\s*]", "\"keySize\": [\"4096\"]");
        if (adapted.equals(realmJson)) {
            throw new IllegalStateException("The realm template has no 3072-bit RSA key to resize");
        }
        return adapted;
    }

    /** A valid, unreserved tenant key; the tenant service applies the same rule (WMS §14 "Provisioning"). */
    public static void requireTenantKey(String tenantKey) {
        if (tenantKey == null || !TENANT_KEY.matcher(tenantKey).matches() || RESERVED_TENANT_KEYS.contains(tenantKey)) {
            throw new IllegalArgumentException("Invalid or reserved tenant key " + tenantKey);
        }
    }

    static String jwksUrls(String template, Map<String, String> serviceJwksUrls) {
        Matcher matcher = JWKS_URL_PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String context = matcher.group(1).toLowerCase(Locale.ROOT);
            String url = serviceJwksUrls.get(context);
            if (url == null || !JWKS_URL.matcher(url).matches()) {
                throw new IllegalArgumentException("A JWKS URL for the " + context + " service is required (D7), got " + url);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(url));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static List<String> users(List<TestUser> users, String realmKey, Map<String, String> passwords,
            Map<String, String> existingPasswords) {
        List<String> userJson = new ArrayList<>();
        for (TestUser user : users) {
            String username = user.persona() + "." + realmKey;
            String kept = existingPasswords.get(username);
            String password = kept != null && KEPT_PASSWORD.matcher(kept).matches() ? kept : password();
            passwords.put(username, password);
            userJson.add(userJson(username, user, realmKey, password));
        }
        return userJson;
    }

    private static String checked(String realm) {
        if (realm.contains("${")) {
            throw new IllegalStateException("Unrendered placeholder in realm template");
        }
        return realm;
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

    static String userJson(String username, TestUser user, String realmKey, String password) {
        String persona = user.persona();
        return """
                { "username": %s, "enabled": true, "email": %s, "emailVerified": true,
                      "firstName": "Test", "lastName": %s,
                      "credentials": [ { "type": "password", "value": %s, "temporary": false } ],
                      "realmRoles": %s, "requiredActions": [] }""".formatted(string(username),
                string(persona + "@" + realmKey + ".rollingstone.test"),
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
     * Tenant realm: {@code java RealmRenderer.java --template T --tenant K --out FILE --credentials-out FILE
     * [--web-redirect URI]... [--web-origin ORIGIN]... [--rf-redirect URI]... [--service-jwks-url CONTEXT=URL]...
     * [--workload-client CLIENT_ID=PRIVATE_KEY_PEM=KEY_ID=scope1,scope2[=ai]]...}
     *
     * <p>Platform realm: {@code java RealmRenderer.java --platform-template T --out FILE --credentials-out FILE
     * [--cli-redirect URI]...}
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
        Map<String, String> jwksUrls = new LinkedHashMap<>();
        for (String spec : options.getOrDefault("service-jwks-url", List.of())) {
            int separator = spec.indexOf('=');
            jwksUrls.put(spec.substring(0, separator), spec.substring(separator + 1));
        }
        Map<String, String> existingPasswords = readCredentials(Path.of(single(options, "credentials-out")));
        Rendered rendered = options.containsKey("platform-template")
                ? renderPlatform(Files.readString(Path.of(single(options, "platform-template"))),
                        options.getOrDefault("cli-redirect", List.of()), PLATFORM_TEST_USERS, existingPasswords)
                : render(Files.readString(Path.of(single(options, "template"))), single(options, "tenant"),
                        options.getOrDefault("web-redirect", List.of()), options.getOrDefault("web-origin", List.of()),
                        options.getOrDefault("rf-redirect", List.of()), jwksUrls, clients, TEST_USERS, existingPasswords);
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

    /** The username=password lines of an earlier credentials file, or nothing if there is none. */
    public static Map<String, String> readCredentials(Path file) throws IOException {
        Map<String, String> passwords = new LinkedHashMap<>();
        if (Files.isRegularFile(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int separator = line.indexOf('=');
                if (!line.startsWith("#") && separator > 0) {
                    passwords.put(line.substring(0, separator).trim(), line.substring(separator + 1).trim());
                }
            }
        }
        return passwords;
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

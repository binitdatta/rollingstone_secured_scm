package com.rollingstone.test.tokens;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import com.rollingstone.security.fips.RollingstoneFips;

/**
 * Test double for several Keycloak tenant realms on one base URL: {@code <baseUrl>/realms/rollingstone-<tenant>}, each
 * realm with its own signing key and JWKS, as in Keycloak. A service configured with
 * {@code rollingstone.security.keycloak-url = baseUrl()} trusts these realms once they are activated on the tenant stream
 * (Phase 3a §2.2). Mints human, AI and service tokens with the realm-template claims. Test-only: the fast path for
 * service tests where real sign-in would need a passkey (privileged roles); realm behaviour itself is tested against
 * real Keycloak.
 *
 * <p>Implements: DEV-03; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.2, §2.3.
 */
public final class TestRealms implements AutoCloseable {

    private static final Pattern REALM_PATH = Pattern.compile("/realms/rollingstone-([a-z0-9-]+)/.*");

    private final HttpServer server;
    private final Map<String, RSAKey> keys = new ConcurrentHashMap<>();
    private final AtomicInteger requests = new AtomicInteger();

    public TestRealms() {
        RollingstoneFips.install();
        try {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            Matcher realm = REALM_PATH.matcher(exchange.getRequestURI().getPath());
            int status = realm.matches() ? 200 : 404;
            byte[] body = realm.matches()
                    ? new JWKSet(key(realm.group(1)).toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8)
                    : new byte[0];
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    /** The stand-in for {@code rollingstone.security.keycloak-url}. */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public String issuer(String tenantKey) {
        return baseUrl() + "/realms/rollingstone-" + tenantKey;
    }

    public int requestCount() {
        return requests.get();
    }

    /** A person's token: actor type human, the given realm roles, no OAuth scope. */
    public String human(String tenantKey, String subject, String audience, String... roles) {
        return token(tenantKey, audience, claims -> claims.subject(subject).claim("azp", "rollingstone-web")
                .claim("actor_type", "human").claim("scope", "openid")
                .claim("realm_access", Map.of("roles", List.of(roles))));
    }

    /** A token with the realm-template claims for a service account; customise before signing. */
    public String token(String tenantKey, String audience, Consumer<JWTClaimsSet.Builder> customizer) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer(tenantKey))
                .subject("service-account-" + UUID.randomUUID())
                .audience(List.of(audience))
                .issueTime(Date.from(now))
                .notBeforeTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .jwtID(UUID.randomUUID().toString())
                .claim("azp", "rollingstone-test-client")
                .claim("typ", "Bearer")
                .claim("tenant", tenantKey)
                .claim("actor_type", "service")
                .claim("scope", "")
                .claim("realm_access", Map.of("roles", List.of()));
        customizer.accept(claims);
        RSAKey key = key(tenantKey);
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                    claims.build());
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private RSAKey key(String tenantKey) {
        return keys.computeIfAbsent(tenantKey, tenant -> {
            try {
                return new RSAKeyGenerator(2048).keyID("test-" + tenant).generate();
            }
            catch (JOSEException ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    @Override
    public void close() {
        server.stop(0);
    }
}

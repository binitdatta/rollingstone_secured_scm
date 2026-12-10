package com.rollingstone.test.containers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.sun.net.httpserver.HttpServer;

/**
 * Stands in for each service's {@code /actuator/jwks} (D7) during tests: serves the public key set of a generated
 * service key at {@code /jwks/<context>}, so the Keycloak container fetches workload keys by JWKS URL exactly as it does
 * from running services. Public keys only; the private halves stay in the test JVM's memory.
 *
 * <p>Containers reach it as {@code host.docker.internal} (mapped to the Docker host gateway), so it listens on every
 * interface: on Linux the gateway is the bridge address, not loopback.
 *
 * <p>Implements: DEV-04, DEV-12; docs/plan/PHASE-3A-SAAS-FOUNDATION.md §2.4 "Tests".
 */
public final class TestJwksServer {

    /** The host name containers use for the Docker host (see {@code withExtraHost(..., "host-gateway")}). */
    public static final String CONTAINER_HOST = "host.docker.internal";

    private static HttpServer server;
    private static final Map<String, String> SETS = new ConcurrentHashMap<>();

    private TestJwksServer() {
    }

    /** Publishes the public half of {@code pair} under {@code /jwks/<context>} and returns the URL containers use. */
    public static synchronized String publish(String context, String keyId, KeyPair pair) {
        start();
        RSAKey publicKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).keyID(keyId).keyUse(KeyUse.SIGNATURE)
                .build();
        SETS.put(context, new JWKSet(publicKey).toString(true));
        return "http://" + CONTAINER_HOST + ":" + server.getAddress().getPort() + "/jwks/" + context;
    }

    private static void start() {
        if (server != null) {
            return;
        }
        try {
            server = HttpServer.create(new InetSocketAddress(0), 0);
        }
        catch (IOException ex) {
            throw new IllegalStateException("Cannot start the test JWKS server", ex);
        }
        server.createContext("/jwks/", exchange -> {
            String context = exchange.getRequestURI().getPath().substring("/jwks/".length());
            String set = SETS.get(context);
            byte[] body = (set == null ? "{\"keys\":[]}" : set).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/jwk-set+json");
            exchange.sendResponseHeaders(set == null ? 404 : 200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }
}

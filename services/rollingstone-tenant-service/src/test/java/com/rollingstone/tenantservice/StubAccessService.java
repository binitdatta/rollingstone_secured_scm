package com.rollingstone.tenantservice;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stand-in for rollingstone-access-service's provisioning endpoint. It records each call with the claims of the
 * bearer token (read only, for assertions: the real service validates it, as its own BootstrapIT proves) and answers
 * GRANTED the first time for a user, UNCHANGED after. {@link #answerWith(int)} makes it fail.
 */
final class StubAccessService {

    record Call(String userId, JsonNode claims) {
    }

    private static final JsonMapper JSON = new JsonMapper();

    private final HttpServer server;
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final Set<String> granted = ConcurrentHashMap.newKeySet();
    private final AtomicInteger status = new AtomicInteger(200);

    StubAccessService() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        server.createContext("/v1/access/bootstrap/administrator-scope", exchange -> {
            String token = exchange.getRequestHeaders().getFirst("Authorization").substring("Bearer ".length());
            JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
            String userId = JSON.readTree(exchange.getRequestBody().readAllBytes()).path("userId").asString();
            calls.add(new Call(userId, claims));
            int answer = status.get();
            byte[] body = answer != 200 ? new byte[0]
                    : ("{\"result\": \"" + (granted.add(userId) ? "GRANTED" : "UNCHANGED") + "\"}")
                            .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer, body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void answerWith(int httpStatus) {
        status.set(httpStatus);
    }

    List<Call> callsFor(String userId) {
        return calls.stream().filter(call -> call.userId().equals(userId)).toList();
    }
}

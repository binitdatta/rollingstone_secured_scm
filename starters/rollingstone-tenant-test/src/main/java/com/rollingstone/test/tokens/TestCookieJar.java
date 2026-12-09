package com.rollingstone.test.tokens;

import java.net.CookieHandler;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A minimal cookie jar for driving the test Keycloak over plain HTTP on localhost. Keycloak marks its session cookies
 * {@code Secure}, which {@link java.net.CookieManager} refuses to send without TLS. Test-only: production traffic is
 * TLS end to end (FEDRAMP §7).
 */
final class TestCookieJar extends CookieHandler {

    private final Map<String, String> cookies = new ConcurrentHashMap<>();

    @Override
    public Map<String, List<String>> get(URI uri, Map<String, List<String>> requestHeaders) {
        if (cookies.isEmpty()) {
            return Map.of();
        }
        StringBuilder header = new StringBuilder();
        cookies.forEach((name, value) -> header.append(header.isEmpty() ? "" : "; ").append(name).append('=').append(value));
        return Map.of("Cookie", List.of(header.toString()));
    }

    @Override
    public void put(URI uri, Map<String, List<String>> responseHeaders) {
        responseHeaders.forEach((name, values) -> {
            if (name != null && name.equalsIgnoreCase("Set-Cookie")) {
                for (String value : values) {
                    String pair = value.split(";", 2)[0];
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String cookieName = pair.substring(0, eq).trim();
                    String cookieValue = pair.substring(eq + 1).trim();
                    String lower = value.toLowerCase();
                    if (cookieValue.isEmpty() || lower.contains("max-age=0") || lower.contains("expires=thu, 01 jan 1970")) {
                        cookies.remove(cookieName);
                    }
                    else {
                        cookies.put(cookieName, cookieValue);
                    }
                }
            }
        });
    }
}

package com.rollingstone.test.tokens;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import com.rollingstone.security.fips.FipsDigests;
import com.rollingstone.security.fips.RollingstoneFips;
import com.rollingstone.test.containers.RollingstoneKeycloak;
import com.rollingstone.test.containers.RollingstoneKeycloak.Realm;
import com.rollingstone.test.containers.RollingstoneKeycloak.Workload;

/**
 * Obtains real tokens from the test Keycloak the way production clients do: client credentials with
 * {@code private_key_jwt} for workloads (DEV-04), and Authorization Code with PKCE S256 for people (FEDRAMP §4),
 * optionally DPoP-bound (DEV-05). Direct access grants stay disabled, so the login form is driven over HTTP.
 *
 * <p>Implements: DEV-04, DEV-05, DEV-06; FEDRAMP §4; docs/plan/PHASE-2-FOUNDATION.md §3.3.
 */
public final class KeycloakTokens {

    private static final Pattern FORM_ACTION = Pattern.compile("<form[^>]*id=\"kc-form-login\"[^>]*action=\"([^\"]+)\"");
    private static final Pattern ANY_FORM_ACTION = Pattern.compile("action=\"([^\"]+)\"");

    /** The token endpoint's JSON response, as a flat map of top-level fields. */
    public record TokenResponse(int status, String body) {

        public String accessToken() {
            return field("access_token");
        }

        public String refreshToken() {
            return field("refresh_token");
        }

        public String tokenType() {
            return field("token_type");
        }

        public String error() {
            return field("error");
        }

        public String field(String name) {
            Matcher matcher = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
            return matcher.find() ? matcher.group(1) : null;
        }
    }

    /** Result of driving the browser login: either an authorization code or the page Keycloak stopped on. */
    public record LoginResult(Optional<String> code, int status, String page, String location) {

        LoginResult(Optional<String> code, HttpResponse<String> response) {
            this(code, response.statusCode(), response.body(), response.headers().firstValue("Location").orElse(""));
        }
    }

    static {
        RollingstoneFips.install();
    }

    private KeycloakTokens() {
    }

    public static TokenResponse clientCredentials(String tenantKey, String clientId) {
        Realm realm = RollingstoneKeycloak.realm(tenantKey);
        Workload workload = realm.workloads().get(clientId);
        String tokenEndpoint = tokenEndpoint(tenantKey);
        return post(HttpClient.newHttpClient(), tokenEndpoint, Map.of(
                "grant_type", "client_credentials",
                "client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
                "client_assertion", clientAssertion(clientId, workload, tokenEndpoint)), Map.of());
    }

    /** Client credentials with {@code private_key_jwt} at any token endpoint (e.g. the master realm's provisioner). */
    public static TokenResponse clientCredentials(String tokenEndpoint, Workload workload) {
        return post(HttpClient.newHttpClient(), tokenEndpoint, Map.of(
                "grant_type", "client_credentials",
                "client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
                "client_assertion", clientAssertion(workload.clientId(), workload, tokenEndpoint)), Map.of());
    }

    /** A client assertion as Spring's NimbusJwtClientAuthenticationParametersConverter builds it. */
    public static String clientAssertion(String clientId, Workload workload, String audience) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(clientId).subject(clientId).audience(audience)
                .jwtID(UUID.randomUUID().toString()).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60)))
                .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(workload.keyId()).build(), claims);
            jwt.sign(new RSASSASigner((RSAPrivateKey) workload.keyPair().getPrivate()));
            return jwt.serialize();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Authorization Code + PKCE S256 for a human client, as the given persona. */
    public static TokenResponse authorizationCode(String tenantKey, String clientId, String redirectUri, String persona,
            ECKey dpopKey) {
        Realm realm = RollingstoneKeycloak.realm(tenantKey);
        Pkce pkce = Pkce.create();
        HttpClient browser = browser();
        LoginResult login = login(browser, tenantKey, clientId, redirectUri, "openid", pkce, realm.username(persona),
                realm.password(persona));
        String code = login.code().orElseThrow(() -> new IllegalStateException(
                "Login did not return a code (status " + login.status() + ")"));
        return exchangeCode(browser, tenantKey, clientId, redirectUri, code, pkce.verifier(), dpopKey);
    }

    public static TokenResponse exchangeCode(HttpClient client, String tenantKey, String clientId, String redirectUri,
            String code, String verifier, ECKey dpopKey) {
        String endpoint = tokenEndpoint(tenantKey);
        Map<String, String> headers = dpopKey == null ? Map.of() : Map.of("DPoP", dpopProof(dpopKey, "POST", endpoint, null));
        return post(client, endpoint, Map.of("grant_type", "authorization_code", "client_id", clientId, "code", code,
                "redirect_uri", redirectUri, "code_verifier", verifier), headers);
    }

    public static TokenResponse refresh(String tenantKey, String clientId, String refreshToken, ECKey dpopKey) {
        String endpoint = tokenEndpoint(tenantKey);
        Map<String, String> headers = dpopKey == null ? Map.of() : Map.of("DPoP", dpopProof(dpopKey, "POST", endpoint, null));
        return post(HttpClient.newHttpClient(), endpoint, Map.of("grant_type", "refresh_token", "client_id", clientId,
                "refresh_token", refreshToken), headers);
    }

    /** Drives the login page; returns the code if Keycloak redirected to the client. */
    public static LoginResult login(HttpClient browser, String tenantKey, String clientId, String redirectUri, String scope,
            Pkce pkce, String username, String password) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("client_id", clientId);
        query.put("response_type", "code");
        query.put("redirect_uri", redirectUri);
        query.put("scope", scope);
        query.put("state", UUID.randomUUID().toString());
        query.put("nonce", UUID.randomUUID().toString());
        if (pkce != null) {
            query.put("code_challenge", pkce.challenge());
            query.put("code_challenge_method", "S256");
        }
        HttpResponse<String> page = get(browser, RollingstoneKeycloak.issuer(tenantKey) + "/protocol/openid-connect/auth?"
                + form(query));
        Optional<String> code = codeFrom(page, redirectUri);
        if (code.isPresent() || page.statusCode() != 200) {
            return new LoginResult(code, page);
        }
        Matcher action = FORM_ACTION.matcher(page.body());
        if (!action.find()) {
            return new LoginResult(Optional.empty(), page);
        }
        HttpResponse<String> submitted = send(browser, HttpRequest.newBuilder(URI.create(unescape(action.group(1))))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("username", username, "password", password,
                        "credentialId", "")))).build());
        // Follow redirects that stay inside Keycloak (required actions, further authenticators), never the client's.
        for (int hops = 0; hops < 5 && submitted.statusCode() / 100 == 3; hops++) {
            String location = submitted.headers().firstValue("Location").orElse("");
            if (location.isEmpty() || location.startsWith(redirectUri)) {
                break;
            }
            submitted = get(browser, URI.create(action.group(1).startsWith("http") ? unescape(action.group(1)) : location)
                    .resolve(location).toString());
        }
        return new LoginResult(codeFrom(submitted, redirectUri), submitted);
    }

    /** Extracts any form action from a page (e.g. to continue a flow). */
    public static Optional<String> firstFormAction(String page) {
        Matcher matcher = ANY_FORM_ACTION.matcher(page);
        return matcher.find() ? Optional.of(unescape(matcher.group(1))) : Optional.empty();
    }

    public static HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new TestCookieJar()).followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }

    public static String tokenEndpoint(String tenantKey) {
        return RollingstoneKeycloak.issuer(tenantKey) + "/protocol/openid-connect/token";
    }

    public static ECKey newDpopKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** A DPoP proof (RFC 9449); {@code accessToken} adds the {@code ath} claim for resource requests. */
    public static String dpopProof(ECKey key, String method, String uri, String accessToken) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().jwtID(UUID.randomUUID().toString())
                .claim("htm", method).claim("htu", uri).issueTime(new Date());
        if (accessToken != null) {
            claims.claim("ath", Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(FipsDigests.sha256(accessToken.getBytes(StandardCharsets.US_ASCII))));
        }
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt"))
                    .jwk(key.toPublicJWK()).build(), claims.build());
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** PKCE S256 verifier and challenge, hashed by BC-FIPS. */
    public record Pkce(String verifier, String challenge) {

        public static Pkce create() {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            String challenge = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(FipsDigests.sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
            return new Pkce(verifier, challenge);
        }
    }

    public static TokenResponse post(HttpClient client, String url, Map<String, String> fields, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)));
        headers.forEach(request::header);
        HttpResponse<String> response = send(client, request.build());
        return new TokenResponse(response.statusCode(), response.body());
    }

    static Optional<String> codeFrom(HttpResponse<String> response, String redirectUri) {
        if (response.statusCode() / 100 != 3) {
            return Optional.empty();
        }
        String location = response.headers().firstValue("Location").orElse("");
        if (!location.startsWith(redirectUri)) {
            return Optional.empty();
        }
        return List.of(URI.create(location).getRawQuery().split("&")).stream()
                .filter(part -> part.startsWith("code="))
                .map(part -> URLDecoder.decode(part.substring(5), StandardCharsets.UTF_8)).findFirst();
    }

    private static HttpResponse<String> get(HttpClient client, String url) {
        return send(client, HttpRequest.newBuilder(URI.create(url)).GET().build());
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) {
        try {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    static String unescape(String html) {
        return html.replace("&amp;", "&");
    }
}

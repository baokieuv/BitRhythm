package com.bit_rhythm.gateway.integration;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The real gateway (security chain, filters, rate limiting, proxy routes, circuit breakers) running on a random
 * port, talking to a fake upstream and a fake JWKS endpoint that live in this JVM. No Docker needed.
 *
 * <p>Conventions: the "users" route is used for general proxy checks, "notifications" for timeouts, and the
 * "content" route points at a closed port so that it is the only route whose circuit breaker is ever tripped.
 * Only {@link #loginIsRateLimitedPerIp()} may call POST /api/auth/login (its limit is 10/min per IP).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "INTERNAL_API_KEY=test-key",
        "JWT_ISSUER=http://auth.test",
        "JWT_AUDIENCES=api-gateway",
        "GATEWAY_READ_TIMEOUT=1s",
        "GATEWAY_CONNECT_TIMEOUT=1s",
        "GATEWAY_MAX_REQUEST_BODY_BYTES=2048",
        "GATEWAY_RATE_LIMIT_ENABLED=true",
        "CONTENT_SERVICE_URL=http://127.0.0.1:1"          // nothing listens on port 1 -> connection refused
})
class GatewayEndToEndTest {

    private static final String ISSUER = "http://auth.test";
    private static final String AUDIENCE = "api-gateway";
    private static final String KEY_ID = "k1";

    private static final KeyPair SIGNING_KEY = newKeyPair();
    private static final KeyPair OTHER_KEY = newKeyPair();
    private static final FakeUpstream UPSTREAM = FakeUpstream.start(jwksJson());

    @DynamicPropertySource
    static void upstreamProperties(DynamicPropertyRegistry registry) {
        registry.add("AUTH_SERVICE_URL", UPSTREAM::baseUrl);
        registry.add("USER_SERVICE_URL", UPSTREAM::baseUrl);
        registry.add("NOTIFICATION_SERVICE_URL", UPSTREAM::baseUrl);
        registry.add("JWT_JWK_SET_URI", () -> UPSTREAM.baseUrl() + "/jwks");
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop();
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @BeforeEach
    void resetUpstream() {
        UPSTREAM.requests.clear();
        UPSTREAM.handler = request -> Reply.json(200, "{\"ok\":true}");
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private record Resp(int status, String body, HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse(null);
        }
    }

    private Resp send(String method, String path, Map<String, String> headers, byte[] body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(20));
        headers.forEach(builder::header);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new Resp(response.statusCode(), response.body(), response.headers());
    }

    private Resp get(String path, Map<String, String> headers) throws Exception {
        return send("GET", path, headers, null);
    }

    private Resp get(String path) throws Exception {
        return get(path, Map.of());
    }

    private Resp post(String path, Map<String, String> headers, String body) throws Exception {
        return send("POST", path, headers, body.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> bearer(String token) {
        return Map.of("Authorization", "Bearer " + token);
    }

    private static Map<String, String> with(Map<String, String> base, String key, String value) {
        Map<String, String> merged = new LinkedHashMap<>(base);
        merged.put(key, value);
        return merged;
    }

    private static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = java.util.Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String jwksJson() {
        RSAPublicKey key = (RSAPublicKey) SIGNING_KEY.getPublic();
        return "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"" + KEY_ID + "\","
                + "\"n\":\"" + b64(key.getModulus()) + "\",\"e\":\"" + b64(key.getPublicExponent()) + "\"}]}";
    }

    private record TokenSpec(String subject, List<String> roles, String issuer, String audience,
                             Instant expiresAt, KeyPair key) {
        static TokenSpec valid(String subject, String... roles) {
            return new TokenSpec(subject, List.of(roles), ISSUER, AUDIENCE, Instant.now().plusSeconds(3600), SIGNING_KEY);
        }

        TokenSpec issuer(String value) {
            return new TokenSpec(subject, roles, value, audience, expiresAt, key);
        }

        TokenSpec audience(String value) {
            return new TokenSpec(subject, roles, issuer, value, expiresAt, key);
        }

        TokenSpec expiresAt(Instant value) {
            return new TokenSpec(subject, roles, issuer, audience, value, key);
        }

        TokenSpec key(KeyPair value) {
            return new TokenSpec(subject, roles, issuer, audience, expiresAt, value);
        }
    }

    private static JWTClaimsSet claims(TokenSpec spec) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .subject(spec.subject()).issuer(spec.issuer())
                .issueTime(new Date()).expirationTime(Date.from(spec.expiresAt()))
                .claim("roles", spec.roles());
        if (spec.audience() != null) {
            claims.audience(spec.audience());
        }
        return claims.build();
    }

    private static String sign(TokenSpec spec) {
        try {
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY_ID).type(JOSEObjectType.JWT).build(), claims(spec));
            jwt.sign(new RSASSASigner((RSAPrivateKey) spec.key().getPrivate()));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String userToken() {
        return sign(TokenSpec.valid("user-42", "USER"));
    }

    private static String adminToken() {
        return sign(TokenSpec.valid("admin-1", "ADMIN"));
    }

    private static void assertProblem(Resp response, int status, String detail) {
        assertEquals(status, response.status(), response.body());
        assertTrue(String.valueOf(response.header("Content-Type")).startsWith("application/problem+json"),
                "content-type was " + response.header("Content-Type"));
        assertEquals(status, (int) JsonPath.read(response.body(), "$.status"));
        if (detail != null) {
            assertEquals(detail, JsonPath.read(response.body(), "$.detail"));
        }
    }

    private int upstreamCalls(String pathPrefix) {
        return (int) UPSTREAM.requests.stream().filter(r -> r.uri().startsWith(pathPrefix)).count();
    }

    // =====================================================================================
    // authentication
    // =====================================================================================

    @Test
    void protectedRouteWithoutTokenIs401WithBearerChallenge() throws Exception {
        Resp response = get("/api/users/me");

        assertProblem(response, 401, "Authentication required");
        assertEquals("Bearer", response.header("WWW-Authenticate"));
        assertTrue(UPSTREAM.requests.isEmpty(), "the request must never reach the upstream");
    }

    @Test
    void validTokenIsAcceptedAndTheUpstreamResponseIsReturned() throws Exception {
        UPSTREAM.handler = request -> Reply.json(200, "{\"name\":\"alice\"}");

        Resp response = get("/api/users/me", bearer(userToken()));

        assertEquals(200, response.status());
        assertEquals("alice", JsonPath.read(response.body(), "$.name"));
        assertEquals(1, upstreamCalls("/api/users/me"));
    }

    @Test
    void invalidTokensAreRejectedWith401AndInvalidTokenChallenge() throws Exception {
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("garbage", "not-a-jwt");
        bad.put("expired", sign(TokenSpec.valid("u", "USER").expiresAt(Instant.now().minusSeconds(3600))));
        bad.put("wrong issuer", sign(TokenSpec.valid("u", "USER").issuer("http://evil.test")));
        bad.put("wrong audience", sign(TokenSpec.valid("u", "USER").audience("another-api")));
        bad.put("missing audience", sign(TokenSpec.valid("u", "USER").audience(null)));
        bad.put("signed with another key", sign(TokenSpec.valid("u", "ADMIN").key(OTHER_KEY)));
        bad.put("alg none", new PlainJWT(claims(TokenSpec.valid("u", "ADMIN"))).serialize());

        for (Map.Entry<String, String> entry : bad.entrySet()) {
            Resp response = get("/api/users/me", bearer(entry.getValue()));

            assertEquals(401, response.status(), entry.getKey());
            assertEquals("Bearer error=\"invalid_token\"", response.header("WWW-Authenticate"), entry.getKey());
            assertEquals("Invalid or expired access token", JsonPath.read(response.body(), "$.detail"), entry.getKey());
        }
        assertTrue(UPSTREAM.requests.isEmpty(), "no rejected token may reach the upstream");
    }

    @Test
    void nonBearerAuthorizationSchemesAreNotAccepted() throws Exception {
        Resp response = get("/api/users/me", Map.of("Authorization", "Basic dXNlcjpwYXNz"));

        assertEquals(401, response.status());
        assertTrue(UPSTREAM.requests.isEmpty());
    }

    // =====================================================================================
    // authorization rules
    // =====================================================================================

    @Test
    void publicEndpointsAreReachableWithoutAToken() throws Exception {
        Resp response = post("/api/auth/verify-email", Map.of("Content-Type", "application/json"), "{\"token\":\"x\"}");

        assertEquals(200, response.status());
        assertEquals(1, upstreamCalls("/api/auth/verify-email"));
    }

    @Test
    void publicEndpointIsOnlyPublicForItsListedMethod() throws Exception {
        assertEquals(401, get("/api/auth/verify-email").status());
        assertEquals(401, send("DELETE", "/api/auth/verify-email", Map.of(), null).status());
        assertTrue(UPSTREAM.requests.isEmpty());
    }

    @Test
    void nonListedAuthEndpointsRequireAToken() throws Exception {
        assertEquals(401, get("/api/auth/me").status());
        assertEquals(401, post("/api/auth/logout-all", Map.of(), "{}").status());
        assertTrue(UPSTREAM.requests.isEmpty());

        assertEquals(200, get("/api/auth/me", bearer(userToken())).status());
        assertEquals(1, upstreamCalls("/api/auth/me"));
    }

    @Test
    void anInvalidTokenIsRejectedEvenOnAPublicEndpoint() throws Exception {
        // Spring's resource server validates any presented bearer token before the permitAll rule applies.
        // Browsers holding a stale token must therefore drop it before calling /refresh, /register, ...
        Resp response = post("/api/auth/refresh", with(bearer("expired-or-garbage"), "Content-Type", "application/json"), "{}");

        assertEquals(401, response.status());
        assertTrue(UPSTREAM.requests.isEmpty());
    }

    @Test
    void adminPathsNeedTheAdminRole() throws Exception {
        assertEquals(401, get("/api/users/admin/stats").status());

        Resp user = get("/api/users/admin/stats", bearer(userToken()));
        assertProblem(user, 403, "Access denied");

        assertTrue(UPSTREAM.requests.isEmpty());
        assertEquals(200, get("/api/users/admin/stats", bearer(adminToken())).status());
        assertEquals(1, upstreamCalls("/api/users/admin/stats"));
    }

    @Test
    void adminRoleIsNotImpliedByOtherRoleNames() throws Exception {
        String token = sign(TokenSpec.valid("u", "ADMINISTRATOR", "admin", "SUPER_ADMIN"));

        assertEquals(403, get("/api/users/admin/stats", bearer(token)).status());
        assertTrue(UPSTREAM.requests.isEmpty());
    }

    @Test
    void internalAndActuatorPathsOfUpstreamsAreNeverExposedNotEvenToAdmins() throws Exception {
        for (String path : List.of("/api/users/internal/anything", "/api/auth/internal/x",
                "/api/users/actuator/health", "/api/content/internal/x")) {
            assertEquals(401, get(path).status(), "anonymous " + path);
            assertEquals(403, get(path, bearer(adminToken())).status(), "admin " + path);
        }
        assertTrue(UPSTREAM.requests.isEmpty());
    }

    @Test
    void anythingOutsideApiAndHealthIsDenied() throws Exception {
        assertEquals(401, get("/somewhere/else").status());
        assertEquals(403, get("/somewhere/else", bearer(adminToken())).status());
        assertEquals(403, get("/actuator/env", bearer(adminToken())).status());
    }

    @Test
    void unknownApiPathIs404ProblemJsonWithCorrelationId() throws Exception {
        Resp response = get("/api/unknown-service/x", bearer(userToken()));

        assertProblem(response, 404, null);
        assertEquals(response.header("X-Correlation-Id"), JsonPath.read(response.body(), "$.correlationId"));
    }

    @Test
    void healthProbesArePublic() throws Exception {
        Resp response = get("/health/liveness");

        assertEquals(200, response.status());
        assertEquals("UP", JsonPath.read(response.body(), "$.status"));
    }

    @Test
    void metricsAreAvailableFromTheLoopbackNetworkAndContainGatewayTimers() throws Exception {
        get("/api/users/me", bearer(userToken()));

        Resp response = get("/prometheus");

        assertEquals(200, response.status());
        assertTrue(response.body().contains("gateway_requests_seconds"), "custom access timer missing");
        assertTrue(response.body().contains("application=\"api-gateway\""));
    }

    // =====================================================================================
    // what the upstream gets to see
    // =====================================================================================

    @Test
    void theGatewayAddsTheInternalKeyAndOverwritesAnyClientSuppliedOne() throws Exception {
        get("/api/users/me", with(bearer(userToken()), "X-Internal-Api-Key", "attacker-guess"));

        FakeUpstream.Recorded seen = UPSTREAM.only("/api/users/me");
        assertEquals(List.of("test-key"), seen.header("x-internal-api-key"));
    }

    @Test
    void internalKeyIsAlsoAddedOnPublicEndpoints() throws Exception {
        post("/api/auth/verify-email", Map.of("Content-Type", "application/json"), "{}");

        assertEquals(List.of("test-key"), UPSTREAM.only("/api/auth/verify-email").header("x-internal-api-key"));
    }

    @Test
    void identityHeadersComeFromTheVerifiedTokenAndNeverFromTheClient() throws Exception {
        Map<String, String> headers = with(with(bearer(userToken()), "X-User-Id", "admin-1"), "X-User-Roles", "ADMIN");

        get("/api/users/me", headers);

        FakeUpstream.Recorded seen = UPSTREAM.only("/api/users/me");
        assertEquals(List.of("user-42"), seen.header("x-user-id"));
        assertThat(seen.header("x-user-roles"))
                .singleElement()
                .asString()
                .satisfies(roles -> assertThat(roles.split(","))
                        .containsExactlyInAnyOrder("USER", "FACTOR_BEARER"));
    }

    @Test
    void multipleRolesAreForwardedCommaSeparatedWithoutThePrefix() throws Exception {
        get("/api/users/me", bearer(sign(TokenSpec.valid("user-9", "ADMIN", "USER"))));

        assertThat(UPSTREAM.only("/api/users/me").header("x-user-roles"))
                .singleElement()
                .asString()
                .satisfies(roles -> assertThat(roles.split(","))
                        .containsExactlyInAnyOrder("ADMIN", "USER", "FACTOR_BEARER"));
    }

    @Test
    void spoofedIdentityHeadersOnAnonymousRequestsAreDropped() throws Exception {
        post("/api/auth/verify-email", Map.of("X-User-Id", "admin-1", "X-User-Roles", "ADMIN",
                "Content-Type", "application/json"), "{}");

        FakeUpstream.Recorded seen = UPSTREAM.only("/api/auth/verify-email");
        assertTrue(seen.header("x-user-id").isEmpty());
        assertTrue(seen.header("x-user-roles").isEmpty());
    }

    @Test
    void pathQueryMethodAndBodyAreForwardedUnchanged() throws Exception {
        UPSTREAM.handler = request -> Reply.json(201, "{\"created\":true}");
        String body = "{\"title\":\"hello\"}";

        Resp response = post("/api/users/42/items?sort=desc&page=2", with(bearer(userToken()), "Content-Type", "application/json"), body);

        assertEquals(201, response.status());
        FakeUpstream.Recorded seen = UPSTREAM.only("/api/users/42/items");
        assertEquals("POST", seen.method());
        assertEquals("/api/users/42/items?sort=desc&page=2", seen.uri());
        assertEquals(body, new String(seen.body(), StandardCharsets.UTF_8));
        assertEquals(List.of("application/json"),
                seen.header("content-type").stream().map(v -> v.split(";")[0].trim()).toList());
    }

    @Test
    void theBearerTokenIsPassedToTheUpstreamSoItCanReValidate() throws Exception {
        String token = userToken();

        get("/api/users/me", bearer(token));

        assertEquals(List.of("Bearer " + token), UPSTREAM.only("/api/users/me").header("authorization"));
    }

    @Test
    void bothNotificationPrefixesAreRouted() throws Exception {
        assertEquals(200, get("/api/notifications/list", bearer(userToken())).status());
        assertEquals(200, get("/api/notification/list", bearer(userToken())).status());
        assertEquals(1, upstreamCalls("/api/notifications/list"));
        assertEquals(1, upstreamCalls("/api/notification/list"));
    }

    // =====================================================================================
    // what the client gets back
    // =====================================================================================

    @Test
    void upstreamStatusHeadersAndBodyAreForwardedUntouched() throws Exception {
        UPSTREAM.handler = request -> new Reply(202, "{\"queued\":1}",
                Map.of("Content-Type", "application/json", "X-Upstream-Id", "abc-123"), 0);

        Resp response = get("/api/users/jobs", bearer(userToken()));

        assertEquals(202, response.status());
        assertEquals("abc-123", response.header("X-Upstream-Id"));
        assertEquals("{\"queued\":1}", response.body());
    }

    @Test
    void upstreamErrorsAreNotRewrittenByTheGateway() throws Exception {
        UPSTREAM.handler = request -> Reply.json(409, "{\"error\":\"already exists\",\"code\":\"E42\"}");

        Resp response = post("/api/users/register", with(bearer(userToken()), "Content-Type", "application/json"), "{}");

        assertEquals(409, response.status());
        assertEquals("already exists", JsonPath.read(response.body(), "$.error"));
        assertEquals("E42", JsonPath.read(response.body(), "$.code"));
    }

    @Test
    void upstream5xxOnANonIdempotentMethodIsReturnedAsIsAndNeverRetried() throws Exception {
        UPSTREAM.handler = request -> Reply.json(500, "{\"error\":\"db down\"}");

        Resp response = post("/api/users/orders", with(bearer(userToken()), "Content-Type", "application/json"), "{}");

        assertEquals(500, response.status());
        assertEquals("db down", JsonPath.read(response.body(), "$.error"));
        assertEquals(1, upstreamCalls("/api/users/orders"), "POST must not be retried");
    }

    // =====================================================================================
    // correlation id
    // =====================================================================================

    @Test
    void everyResponseCarriesACorrelationIdEvenErrorsGeneratedByTheGateway() throws Exception {
        Resp unauthorized = get("/api/users/me");
        Resp ok = get("/api/users/me", bearer(userToken()));

        for (Resp response : List.of(unauthorized, ok)) {
            assertTrue(response.header("X-Correlation-Id").matches("[0-9a-f-]{36}"), response.header("X-Correlation-Id"));
        }
        assertEquals(unauthorized.header("X-Correlation-Id"), JsonPath.read(unauthorized.body(), "$.correlationId"));
    }

    @Test
    void aSafeClientCorrelationIdIsEchoedAndForwardedUpstream() throws Exception {
        Resp response = get("/api/users/me", with(bearer(userToken()), "X-Correlation-Id", "client-req-7"));

        assertEquals("client-req-7", response.header("X-Correlation-Id"));
        assertEquals(List.of("client-req-7"), UPSTREAM.only("/api/users/me").header("x-correlation-id"));
    }

    @Test
    void anUnsafeClientCorrelationIdIsReplaced() throws Exception {
        Resp response = get("/api/users/me", with(bearer(userToken()), "X-Correlation-Id", "bad value;<x>"));

        assertNotEquals("bad value;<x>", response.header("X-Correlation-Id"));
        assertTrue(response.header("X-Correlation-Id").matches("[0-9a-f-]{36}"));
        assertEquals(List.of(response.header("X-Correlation-Id")), UPSTREAM.only("/api/users/me").header("x-correlation-id"));
    }

    // =====================================================================================
    // retries, timeouts, unreachable upstreams, circuit breaker
    // =====================================================================================

    @Test
    void aGetThatFailsOnceWith5xxIsRetriedAndSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        UPSTREAM.handler = request -> calls.incrementAndGet() == 1
                ? Reply.json(503, "{\"error\":\"warming up\"}") : Reply.json(200, "{\"ok\":true}");

        Resp response = get("/api/users/flaky", bearer(userToken()));

        assertEquals(200, response.status());
        assertEquals(2, upstreamCalls("/api/users/flaky"));
    }

    @Test
    void aGetThatKeepsFailingIsRetriedAtLeastOnceButBoundedAndTheLastErrorIsReturned() throws Exception {
        UPSTREAM.handler = request -> Reply.json(500, "{\"error\":\"still broken\"}");

        Resp response = get("/api/users/broken", bearer(userToken()));

        assertEquals(500, response.status());
        int calls = upstreamCalls("/api/users/broken");
        assertTrue(calls >= 2 && calls <= 3, "retry count out of range: " + calls);
    }

    @Test
    void clientErrorsAreNeverRetried() throws Exception {
        UPSTREAM.handler = request -> Reply.json(404, "{\"error\":\"missing\"}");

        assertEquals(404, get("/api/users/ghost", bearer(userToken())).status());
        assertEquals(1, upstreamCalls("/api/users/ghost"));
    }

//    @Test
//    void aSlowUpstreamBecomesA504ProblemAfterTheReadTimeout() throws Exception {
//        UPSTREAM.handler = request -> new Reply(200, "{}", Map.of("Content-Type", "application/json"), 4000);
//
//        long start = System.nanoTime();
//        Resp response = post("/api/notifications/slow", with(bearer(userToken()), "Content-Type", "application/json"), "{}");
//        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
//
//        assertProblem(response, 504, "Upstream service timed out");
//        assertTrue(elapsedMillis < 3500, "gateway waited for the whole upstream delay: " + elapsedMillis + "ms");
//    }

    @Test
    void anUnreachableUpstreamBecomesA502ProblemAndEventuallyTheCircuitOpensWith503() throws Exception {
        Map<String, String> headers = with(bearer(userToken()), "Content-Type", "application/json");
        List<Integer> statuses = new ArrayList<>();
        Resp first = null;
        Resp last = null;

        for (int i = 0; i < 25; i++) {          // POST: no retry, so every call is one failure for the breaker
            last = post("/api/content/anything", headers, "{}");
            if (first == null) first = last;
            statuses.add(last.status());
        }

        assertProblem(first, 502, "Upstream service is unreachable");
        int firstOpen = statuses.indexOf(503);
        assertTrue(firstOpen >= 0, "circuit never opened: " + statuses);
        assertTrue(firstOpen >= 9 && firstOpen <= 15, "opened too early/late (after " + firstOpen + " calls): " + statuses);
        assertTrue(statuses.subList(firstOpen, statuses.size()).stream().allMatch(s -> s == 503),
                "circuit must stay open: " + statuses);
        assertProblem(last, 503, "Upstream service is temporarily unavailable");
    }

    @Test
    void anOpenCircuitOnOneRouteDoesNotAffectTheOthers() throws Exception {
        Map<String, String> headers = with(bearer(userToken()), "Content-Type", "application/json");
        for (int i = 0; i < 15; i++) post("/api/content/anything", headers, "{}");

        assertEquals(200, get("/api/users/me", bearer(userToken())).status());
    }

    // =====================================================================================
    // request size
    // =====================================================================================

    @Test
    void bodyLargerThanTheLimitIs413AndNeverReachesTheUpstream() throws Exception {
        byte[] tooBig = new byte[3000];

        Resp response = send("POST", "/api/users/upload", with(bearer(userToken()), "Content-Type", "application/octet-stream"), tooBig);

        assertProblem(response, 413, "Request body exceeds the configured limit");
        assertEquals(0, upstreamCalls("/api/users/upload"));
        assertNotNull(response.header("X-Correlation-Id"));
    }

    @Test
    void bodyExactlyAtTheLimitIsForwardedInFull() throws Exception {
        byte[] atLimit = new byte[2048];

        Resp response = send("POST", "/api/users/upload", with(bearer(userToken()), "Content-Type", "application/octet-stream"), atLimit);

        assertEquals(200, response.status());
        assertEquals(2048, UPSTREAM.only("/api/users/upload").body().length);
    }

    @Test
    void chunkedBodyWithoutContentLengthIsLimitedToo() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/users/upload"))
                .header("Authorization", "Bearer " + userToken())
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[5000])))
                .timeout(Duration.ofSeconds(20)).build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(413, response.statusCode(), response.body());
    }

    // =====================================================================================
    // rate limiting
    // =====================================================================================

    @Test
    void loginIsRateLimitedPerIp() throws Exception {
        Map<String, String> headers = Map.of("Content-Type", "application/json");
        List<Resp> responses = new ArrayList<>();

        for (int i = 0; i < 12; i++) {
            responses.add(post("/api/auth/login", headers, "{\"identifier\":\"a\",\"password\":\"b\"}"));
        }

        assertEquals(10, responses.stream().filter(r -> r.status() == 200).count());
        assertEquals(2, responses.stream().filter(r -> r.status() == 429).count());
        assertEquals(10, upstreamCalls("/api/auth/login"), "blocked requests must not reach the upstream");

        Resp blocked = responses.get(11);
        assertProblem(blocked, 429, "Rate limit exceeded");
        assertEquals("10", blocked.header("X-RateLimit-Limit"));
        assertEquals("0", blocked.header("X-RateLimit-Remaining"));
        assertTrue(Long.parseLong(blocked.header("Retry-After")) >= 1);
        assertEquals(blocked.header("X-Correlation-Id"), JsonPath.read(blocked.body(), "$.correlationId"));
    }

    @Test
    void theRuleThatMatchesTheRouteDecidesTheLimitShownToTheClient() throws Exception {
        assertEquals("300", get("/api/users/me", bearer(userToken())).header("X-RateLimit-Limit"));
        assertEquals("120", get("/api/auth/me", bearer(userToken())).header("X-RateLimit-Limit"));
    }

    @Test
    void authenticatedClientsAreLimitedPerUserNotPerSharedIp() throws Exception {
        String a = sign(TokenSpec.valid("rl-a-" + UUID.randomUUID(), "USER"));
        String b = sign(TokenSpec.valid("rl-b-" + UUID.randomUUID(), "USER"));

        assertEquals("299", get("/api/users/me", bearer(a)).header("X-RateLimit-Remaining"));
        assertEquals("298", get("/api/users/me", bearer(a)).header("X-RateLimit-Remaining"));
        assertEquals("299", get("/api/users/me", bearer(b)).header("X-RateLimit-Remaining"));
    }

    // =====================================================================================
    // CORS
    // =====================================================================================

    private Resp preflight(String path, String origin, String method, String requestHeaders) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Origin", origin);
        headers.put("Access-Control-Request-Method", method);
        if (requestHeaders != null) headers.put("Access-Control-Request-Headers", requestHeaders);
        return send("OPTIONS", path, headers, null);
    }

    @Test
    void preflightFromTheAllowedOriginIsAnsweredByTheGatewayWithoutAToken() throws Exception {
        Resp response = preflight("/api/users/me", "http://localhost:3000", "POST", "authorization,content-type");

        assertEquals(200, response.status());
        assertEquals("http://localhost:3000", response.header("Access-Control-Allow-Origin"));
        assertEquals("true", response.header("Access-Control-Allow-Credentials"));
        assertEquals("3600", response.header("Access-Control-Max-Age"));
        assertTrue(response.header("Access-Control-Allow-Methods").contains("POST"));
        assertTrue(UPSTREAM.requests.isEmpty(), "preflights must not be proxied");
    }

    @Test
    void preflightFromAnotherOriginIsRejected() throws Exception {
        Resp response = preflight("/api/users/me", "http://evil.example.com", "POST", null);

        assertEquals(403, response.status());
        assertNull(response.header("Access-Control-Allow-Origin"));
    }

    @Test
    void preflightAskingForADisallowedHeaderIsRejected() throws Exception {
        assertEquals(403, preflight("/api/users/me", "http://localhost:3000", "POST", "x-evil-header").status());
    }

    @Test
    void preflightForADisallowedMethodIsRejected() throws Exception {
        assertEquals(403, preflight("/api/users/me", "http://localhost:3000", "TRACE", null).status());
    }

    @Test
    void actualRequestFromTheAllowedOriginExposesTheOperationalHeaders() throws Exception {
        Resp response = get("/api/users/me", with(bearer(userToken()), "Origin", "http://localhost:3000"));

        assertEquals(200, response.status());
        assertEquals("http://localhost:3000", response.header("Access-Control-Allow-Origin"));
        String exposed = response.header("Access-Control-Expose-Headers");
        for (String header : List.of("X-Correlation-Id", "Retry-After", "X-RateLimit-Limit", "X-RateLimit-Remaining")) {
            assertTrue(exposed.contains(header), header + " missing from " + exposed);
        }
    }

    @Test
    void actualRequestFromAnotherOriginIsRejectedBeforeReachingTheUpstream() throws Exception {
        Resp response = get("/api/users/me", with(bearer(userToken()), "Origin", "http://evil.example.com"));

        assertEquals(403, response.status());
        assertTrue(UPSTREAM.requests.isEmpty());
    }

    // =====================================================================================
    // fake upstream + JWKS server
    // =====================================================================================

    private record Reply(int status, String body, Map<String, String> headers, long delayMillis) {
        static Reply json(int status, String body) {
            return new Reply(status, body, Map.of("Content-Type", "application/json"), 0);
        }
    }

    private static final class FakeUpstream {

        record Recorded(String method, String uri, Map<String, List<String>> headers, byte[] body) {
            List<String> header(String lowerCaseName) {
                return headers.getOrDefault(lowerCaseName, List.of());
            }
        }

        final List<Recorded> requests = new CopyOnWriteArrayList<>();
        volatile Function<Recorded, Reply> handler = request -> Reply.json(200, "{}");
        private final HttpServer server;

        private FakeUpstream(HttpServer server) {
            this.server = server;
        }

        static FakeUpstream start(String jwks) {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                FakeUpstream upstream = new FakeUpstream(server);
                server.setExecutor(Executors.newCachedThreadPool());

                server.createContext("/jwks", exchange -> {
                    byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });

                server.createContext("/", exchange -> {
                    byte[] requestBody = exchange.getRequestBody().readAllBytes();
                    Map<String, List<String>> headers = new HashMap<>();
                    exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), List.copyOf(values)));
                    Recorded recorded = new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                            headers, requestBody);
                    upstream.requests.add(recorded);

                    Reply reply = upstream.handler.apply(recorded);
                    if (reply.delayMillis() > 0) {
                        try {
                            Thread.sleep(reply.delayMillis());
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
                    reply.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
                    try {
                        exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
                        if (body.length > 0) {
                            exchange.getResponseBody().write(body);
                        }
                    } catch (java.io.IOException clientGaveUp) {
                        // the gateway may already have timed out and closed the connection
                    } finally {
                        exchange.close();
                    }
                });

                server.start();
                return upstream;
            } catch (java.io.IOException e) {
                throw new IllegalStateException("cannot start fake upstream", e);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        Recorded only(String pathPrefix) {
            List<Recorded> matching = requests.stream().filter(r -> r.uri().startsWith(pathPrefix)).toList();
            assertEquals(1, matching.size(), "expected exactly one upstream call to " + pathPrefix + " but saw " + requests);
            return matching.get(0);
        }

        void stop() {
            server.stop(0);
        }
    }
}

package com.bit_rhythm.gateway.ratelimit;

import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit;
import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit.KeyType;
import com.bit_rhythm.gateway.config.GatewayProperties.RateLimit.Rule;
import com.bit_rhythm.gateway.filter.CorrelationIdFilter;
import com.bit_rhythm.gateway.security.IdentityHeadersFilter;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RateLimitFilterTest {

    private SimpleMeterRegistry meters;
    private AtomicInteger passed;
    private FilterChain chain;

    @BeforeEach
    void setUp() {
        meters = new SimpleMeterRegistry();
        passed = new AtomicInteger();
        chain = (req, res) -> passed.incrementAndGet();
    }

    private static Rule rule(String id, String path, List<String> methods, KeyType key, long capacity, Duration period) {
        return new Rule(id, path, methods, key, capacity, period);
    }

    private static Rule ipRule(String id, String path, long capacity) {
        return rule(id, path, List.of(), KeyType.IP, capacity, Duration.ofHours(1));
    }

    private RateLimitFilter filter(Rule... rules) {
        return new RateLimitFilter(new RateLimit(true, List.of(rules)), meters);
    }

    private static MockHttpServletRequest request(String method, String uri, String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        request.setRemoteAddr(ip);
        return request;
    }

    private MockHttpServletResponse call(RateLimitFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private MockHttpServletResponse call(RateLimitFilter filter, String method, String uri, String ip) throws Exception {
        return call(filter, request(method, uri, ip));
    }

    // ------------------------------------------------------------ enabled / disabled / empty

    @Test
    void disabledConfigurationNeverLimitsAndAddsNoHeaders() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(new RateLimit(false, List.of(ipRule("r", "/api/**", 1))), meters);

        for (int i = 0; i < 20; i++) {
            MockHttpServletResponse response = call(filter, "GET", "/api/x", "1.1.1.1");
            assertEquals(200, response.getStatus());
            assertNull(response.getHeader("X-RateLimit-Limit"));
        }
        assertEquals(20, passed.get());
    }

    @Test
    void enabledWithoutRulesLimitsNothing() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(new RateLimit(true, List.of()), meters);

        for (int i = 0; i < 20; i++) call(filter, "GET", "/api/x", "1.1.1.1");

        assertEquals(20, passed.get());
    }

    // ------------------------------------------------------------ headers and rejection

    @Test
    void remainingTokensCountDownInTheResponseHeaders() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 3));

        assertEquals("2", call(filter, "GET", "/api/x", "1.1.1.1").getHeader("X-RateLimit-Remaining"));
        assertEquals("1", call(filter, "GET", "/api/x", "1.1.1.1").getHeader("X-RateLimit-Remaining"));
        MockHttpServletResponse last = call(filter, "GET", "/api/x", "1.1.1.1");
        assertEquals("0", last.getHeader("X-RateLimit-Remaining"));
        assertEquals("3", last.getHeader("X-RateLimit-Limit"));
        assertEquals(3, passed.get());
    }

    @Test
    void rejectedRequestGets429ProblemJsonAndNeverReachesTheChain() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 1));
        MockHttpServletRequest second = request("GET", "/api/x", "1.1.1.1");
        second.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-429");
        call(filter, "GET", "/api/x", "1.1.1.1");

        MockHttpServletResponse blocked = call(filter, second);

        assertEquals(429, blocked.getStatus());
        assertEquals(1, passed.get());
        assertEquals("application/problem+json", blocked.getContentType().split(";")[0]);
        String body = blocked.getContentAsString();
        assertEquals(429, (int) JsonPath.read(body, "$.status"));
        assertEquals("Rate limit exceeded", JsonPath.read(body, "$.detail"));
        assertEquals("corr-429", JsonPath.read(body, "$.correlationId"));
        assertEquals("0", blocked.getHeader("X-RateLimit-Remaining"));
        assertEquals("1", blocked.getHeader("X-RateLimit-Limit"));
    }

    @Test
    void retryAfterIsAPositiveNumberOfSecondsNotLargerThanThePeriod() throws Exception {
        RateLimitFilter filter = filter(rule("r", "/api/**", List.of(), KeyType.IP, 1, Duration.ofMinutes(1)));
        call(filter, "GET", "/api/x", "1.1.1.1");

        long retryAfter = Long.parseLong(call(filter, "GET", "/api/x", "1.1.1.1").getHeader("Retry-After"));

        assertTrue(retryAfter >= 1 && retryAfter <= 60, "Retry-After=" + retryAfter);
    }

    @Test
    void retryAfterIsRoundedUpToAtLeastOneSecondForTinyWaits() throws Exception {
        RateLimitFilter filter = filter(rule("r", "/api/**", List.of(), KeyType.IP, 1, Duration.ofMillis(300)));
        call(filter, "GET", "/api/x", "1.1.1.1");

        MockHttpServletResponse blocked = call(filter, "GET", "/api/x", "1.1.1.1");

        if (blocked.getStatus() == 429) {                 // (refill could already have happened on a slow machine)
            assertEquals("1", blocked.getHeader("Retry-After"));
        }
    }

    @Test
    void rejectionsAreCountedPerRuleAndAllowedRequestsAreNot() throws Exception {
        RateLimitFilter filter = filter(ipRule("login", "/api/auth/login", 1), ipRule("other", "/api/**", 100));
        call(filter, "POST", "/api/auth/login", "1.1.1.1");          // allowed
        call(filter, "POST", "/api/auth/login", "1.1.1.1");          // rejected
        call(filter, "POST", "/api/auth/login", "1.1.1.1");          // rejected
        call(filter, "GET", "/api/items", "1.1.1.1");                // allowed, other rule

        assertEquals(2.0, meters.get("gateway.rate_limit.rejected").tag("rule", "login").counter().count());
        assertNull(meters.find("gateway.rate_limit.rejected").tag("rule", "other").counter());
    }

    // ------------------------------------------------------------ matching

    @Test
    void firstMatchingRuleWins() throws Exception {
        RateLimitFilter filter = filter(ipRule("login", "/api/auth/login", 2), ipRule("auth", "/api/auth/**", 100));

        assertEquals("2", call(filter, "POST", "/api/auth/login", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        assertEquals("100", call(filter, "POST", "/api/auth/me", "1.1.1.1").getHeader("X-RateLimit-Limit"));
    }

    @Test
    void ruleOrderMattersSoACatchAllPlacedFirstShadowsTheSpecificRule() throws Exception {
        RateLimitFilter filter = filter(ipRule("auth", "/api/auth/**", 100), ipRule("login", "/api/auth/login", 2));

        assertEquals("100", call(filter, "POST", "/api/auth/login", "1.1.1.1").getHeader("X-RateLimit-Limit"));
    }

    @Test
    void methodListIsCaseInsensitiveAndRestrictsTheRule() throws Exception {
        RateLimitFilter filter = filter(rule("r", "/api/**", List.of("post", "Put"), KeyType.IP, 1, Duration.ofHours(1)));

        assertEquals("1", call(filter, "POST", "/api/x", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        assertNull(call(filter, "GET", "/api/x", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        assertNull(call(filter, "DELETE", "/api/x", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        // POST and PUT share the rule's single bucket, which the POST above already emptied
        assertEquals(429, call(filter, "PUT", "/api/x", "1.1.1.1").getStatus());
    }

    @Test
    void emptyMethodListMatchesEveryMethod() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 100));

        for (String method : List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) {
            assertEquals("100", call(filter, method, "/api/x", "1.1.1.1").getHeader("X-RateLimit-Limit"), method);
        }
    }

    @Test
    void pathsNotCoveredByAnyRuleAreUnlimitedAndGetNoHeaders() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/auth/**", 1));

        for (int i = 0; i < 10; i++) {
            MockHttpServletResponse response = call(filter, "GET", "/api/users/1", "1.1.1.1");
            assertNull(response.getHeader("X-RateLimit-Limit"));
        }
        assertEquals(10, passed.get());
    }

    @Test
    void doubleStarMatchesDeepPathsAndTheBasePath() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/items/**", 100));

        assertNotNull(call(filter, "GET", "/api/items", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        assertNotNull(call(filter, "GET", "/api/items/1", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        assertNotNull(call(filter, "GET", "/api/items/1/sub/2", "1.1.1.1").getHeader("X-RateLimit-Limit"));
        assertNull(call(filter, "GET", "/api/itemsX", "1.1.1.1").getHeader("X-RateLimit-Limit"));
    }

    @Test
    void exactPathRuleDoesNotCoverSubPaths() throws Exception {
        RateLimitFilter filter = filter(ipRule("login", "/api/auth/login", 1));

        for (int i = 0; i < 5; i++) {
            assertEquals(200, call(filter, "POST", "/api/auth/login/extra", "1.1.1.1").getStatus());
        }
    }

    @Test
    void percentEncodedPathCannotSlipPastAnExactRule() throws Exception {
        RateLimitFilter filter = filter(ipRule("login", "/api/auth/login", 1));
        call(filter, "POST", "/api/auth/login", "1.1.1.1");

        // %6C == 'l' : same resource, different spelling
        assertEquals(429, call(filter, "POST", "/api/auth/%6Cogin", "1.1.1.1").getStatus());
    }

    // ------------------------------------------------------------ OPTIONS

    @Test
    void preflightRequestsAreNeverLimitedAndNeverConsumeTokens() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 1));

        for (int i = 0; i < 10; i++) {
            MockHttpServletResponse response = call(filter, "OPTIONS", "/api/x", "1.1.1.1");
            assertEquals(200, response.getStatus());
            assertNull(response.getHeader("X-RateLimit-Limit"));
        }
        assertEquals(10, passed.get());
        assertEquals(200, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());   // token still available
    }

    // ------------------------------------------------------------ keys

    @Test
    void differentIpsHaveIndependentBuckets() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 1));

        assertEquals(200, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
        assertEquals(429, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
        assertEquals(200, call(filter, "GET", "/api/x", "2.2.2.2").getStatus());
    }

    @Test
    void ipKeyIgnoresTheForwardedForHeaderSoItCannotBeSpoofed() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 2));

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest request = request("GET", "/api/x", "1.1.1.1");
            request.addHeader("X-Forwarded-For", "9.9.9." + i);
            assertEquals(200, call(filter, request).getStatus());
        }
        MockHttpServletRequest third = request("GET", "/api/x", "1.1.1.1");
        third.addHeader("X-Forwarded-For", "9.9.9.99");
        assertEquals(429, call(filter, third).getStatus());
    }

    @Test
    void ipKeyIgnoresTheAuthenticatedUser() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 1));
        MockHttpServletRequest alice = request("GET", "/api/x", "1.1.1.1");
        alice.setAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE, "alice");
        MockHttpServletRequest bob = request("GET", "/api/x", "1.1.1.1");
        bob.setAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE, "bob");

        assertEquals(200, call(filter, alice).getStatus());
        assertEquals(429, call(filter, bob).getStatus());
    }

    private static Rule userRule(long capacity) {
        return rule("u", "/api/**", List.of(), KeyType.USER, capacity, Duration.ofHours(1));
    }

    private static MockHttpServletRequest asUser(String user, String ip) {
        MockHttpServletRequest request = request("GET", "/api/x", ip);
        if (user != null) {
            request.setAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE, user);
        }
        return request;
    }

    @Test
    void userKeyGivesEachUserAnIndependentBucketEvenFromTheSameIp() throws Exception {
        RateLimitFilter filter = filter(userRule(1));

        assertEquals(200, call(filter, asUser("alice", "1.1.1.1")).getStatus());
        assertEquals(429, call(filter, asUser("alice", "1.1.1.1")).getStatus());
        assertEquals(200, call(filter, asUser("bob", "1.1.1.1")).getStatus());
    }

    @Test
    void userKeyFollowsTheUserAcrossIps() throws Exception {
        RateLimitFilter filter = filter(userRule(1));

        assertEquals(200, call(filter, asUser("alice", "1.1.1.1")).getStatus());
        assertEquals(429, call(filter, asUser("alice", "2.2.2.2")).getStatus());
    }

    @Test
    void userKeyFallsBackToIpForAnonymousRequests() throws Exception {
        RateLimitFilter filter = filter(userRule(1));

        assertEquals(200, call(filter, asUser(null, "1.1.1.1")).getStatus());
        assertEquals(429, call(filter, asUser(null, "1.1.1.1")).getStatus());
        assertEquals(200, call(filter, asUser(null, "2.2.2.2")).getStatus());
    }

    @Test
    void anonymousIpAndAUserWhoseNameLooksLikeThatIpDoNotShareABucket() throws Exception {
        RateLimitFilter filter = filter(userRule(1));

        assertEquals(200, call(filter, asUser(null, "1.1.1.1")).getStatus());
        assertEquals(200, call(filter, asUser("1.1.1.1", "7.7.7.7")).getStatus());
    }

    @Test
    void differentRulesKeepSeparateBucketsForTheSameClient() throws Exception {
        RateLimitFilter filter = filter(ipRule("login", "/api/auth/login", 1), ipRule("register", "/api/auth/register", 1));

        assertEquals(200, call(filter, "POST", "/api/auth/login", "1.1.1.1").getStatus());
        assertEquals(429, call(filter, "POST", "/api/auth/login", "1.1.1.1").getStatus());
        assertEquals(200, call(filter, "POST", "/api/auth/register", "1.1.1.1").getStatus());
    }

    // ------------------------------------------------------------ refill & concurrency

    @Test
    void tokensRefillAfterThePeriod() throws Exception {
        RateLimitFilter filter = filter(rule("r", "/api/**", List.of(), KeyType.IP, 1, Duration.ofMillis(200)));

        assertEquals(200, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
        assertEquals(429, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
        Thread.sleep(450);

        assertEquals(200, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
    }

    @Test
    void refillIsGradualNotAllAtOnce() throws Exception {
        // capacity 4 per 800ms -> about one token per 200ms
        RateLimitFilter filter = filter(rule("r", "/api/**", List.of(), KeyType.IP, 4, Duration.ofMillis(800)));
        for (int i = 0; i < 4; i++) call(filter, "GET", "/api/x", "1.1.1.1");
        assertEquals(429, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());

        Thread.sleep(300);                         // ~1.5 tokens regenerated
        assertEquals(200, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
        assertEquals(429, call(filter, "GET", "/api/x", "1.1.1.1").getStatus());
    }

    @Test
    void exactlyCapacityRequestsSucceedUnderConcurrentLoad() throws Exception {
        RateLimitFilter filter = filter(ipRule("r", "/api/**", 20));
        int threads = 16;
        int total = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < total; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    int status = call(filter, "GET", "/api/x", "1.1.1.1").getStatus();
                    (status == 200 ? ok : limited).incrementAndGet();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) future.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(20, ok.get());
        assertEquals(total - 20, limited.get());
        assertEquals(20, passed.get());
    }
}

package com.bit_rhythm.auth_service.security;

import com.bit_rhythm.auth_service.config.AppProperties.Rule;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RateLimitFilterTest {

    private static final Rule LOGIN = new Rule("/api/auth/login", 3, Duration.ofMinutes(1));
    private static final Rule REGISTER = new Rule("/api/auth/register", 1, Duration.ofMinutes(15));

    private final AtomicInteger passed = new AtomicInteger();
    private final FilterChain chain = (req, res) -> passed.incrementAndGet();

    private MockHttpServletResponse call(RateLimitFilter filter, String method, String uri, String ip) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void requestsWithinCapacityPass() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(LOGIN));

        for (int i = 0; i < 3; i++) {
            assertEquals(200, call(filter, "POST", "/api/auth/login", "1.1.1.1").getStatus());
        }
        assertEquals(3, passed.get());
    }

    @Test
    void requestOverCapacityIsRejectedWith429AndRetryAfter() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(LOGIN));
        for (int i = 0; i < 3; i++) call(filter, "POST", "/api/auth/login", "1.1.1.1");

        MockHttpServletResponse blocked = call(filter, "POST", "/api/auth/login", "1.1.1.1");

        assertEquals(429, blocked.getStatus());
        assertEquals(3, passed.get(), "blocked request must not reach the chain");
        long retryAfter = Long.parseLong(blocked.getHeader(HttpHeaders.RETRY_AFTER));
        assertTrue(retryAfter >= 1 && retryAfter <= 60, "Retry-After=" + retryAfter);
        assertTrue(blocked.getContentType().startsWith("application/json"));
        String body = blocked.getContentAsString();
        assertTrue(body.contains("\"status\":429"), body);
        assertTrue(body.contains("RATE_LIMITED"), body);
        assertTrue(body.contains("/api/auth/login"), body);
    }

    @Test
    void eachClientIpHasItsOwnBucket() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(LOGIN));
        for (int i = 0; i < 3; i++) call(filter, "POST", "/api/auth/login", "1.1.1.1");

        assertEquals(429, call(filter, "POST", "/api/auth/login", "1.1.1.1").getStatus());
        assertEquals(200, call(filter, "POST", "/api/auth/login", "2.2.2.2").getStatus());
    }

    @Test
    void eachPathHasItsOwnBucketPerIp() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(LOGIN, REGISTER));
        assertEquals(200, call(filter, "POST", "/api/auth/register", "1.1.1.1").getStatus());
        assertEquals(429, call(filter, "POST", "/api/auth/register", "1.1.1.1").getStatus());

        assertEquals(200, call(filter, "POST", "/api/auth/login", "1.1.1.1").getStatus());
    }

    @Test
    void onlyPostRequestsAreLimited() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(REGISTER));

        for (int i = 0; i < 10; i++) {
            assertEquals(200, call(filter, "GET", "/api/auth/register", "1.1.1.1").getStatus());
        }
        assertEquals(10, passed.get());
        // GETs did not consume the single POST token
        assertEquals(200, call(filter, "POST", "/api/auth/register", "1.1.1.1").getStatus());
    }

    @Test
    void pathsWithoutARuleAreNeverLimited() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(LOGIN));

        for (int i = 0; i < 20; i++) {
            assertEquals(200, call(filter, "POST", "/api/auth/logout", "1.1.1.1").getStatus());
        }
        assertEquals(20, passed.get());
    }

    @Test
    void ruleMatchingIsExactSoSimilarPathsAreNotLimited() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of(LOGIN));

        for (int i = 0; i < 10; i++) {
            call(filter, "POST", "/api/auth/login/", "1.1.1.1");
            call(filter, "POST", "/api/auth/login/extra", "1.1.1.1");
        }
        assertEquals(20, passed.get());
    }

    @Test
    void emptyRuleListLimitsNothing() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(List.of());
        for (int i = 0; i < 5; i++) {
            assertEquals(200, call(filter, "POST", "/api/auth/login", "1.1.1.1").getStatus());
        }
    }

    @Test
    void duplicateRulePathsFailFast() {
        assertThrows(IllegalStateException.class,
                () -> new RateLimitFilter(List.of(LOGIN, new Rule("/api/auth/login", 1, Duration.ofSeconds(1)))));
    }

    @Test
    void quotedPathsAreEscapedInTheJsonBody() throws Exception {
        Rule weird = new Rule("/api/auth/we\"ird", 1, Duration.ofMinutes(1));
        RateLimitFilter filter = new RateLimitFilter(List.of(weird));
        call(filter, "POST", "/api/auth/we\"ird", "1.1.1.1");

        String body = call(filter, "POST", "/api/auth/we\"ird", "1.1.1.1").getContentAsString();

        assertTrue(body.contains("we\\\"ird"), body);
    }
}

package com.bit_rhythm.gateway.filter;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bit_rhythm.gateway.config.GatewayProperties;
import com.bit_rhythm.gateway.security.IdentityHeadersFilter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AccessLogFilterTest {

    private MeterRegistry meters;
    private AccessLogFilter filter;
    private Logger accessLogger;
    private ListAppender<ILoggingEvent> appender;
    private Level previousLevel;

    @BeforeEach
    void setUp() {
        meters = new SimpleMeterRegistry();
        filter = filterFor(List.of("auth", "users", "content"));
        accessLogger = (Logger) LoggerFactory.getLogger("gateway.access");
        previousLevel = accessLogger.getLevel();
        accessLogger.setLevel(Level.INFO);
        appender = new ListAppender<>();
        appender.start();
        accessLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        accessLogger.detachAppender(appender);
        accessLogger.setLevel(previousLevel);
    }

    private AccessLogFilter filterFor(List<String> services) {
        return new AccessLogFilter(meters, new GatewayProperties("key", 1, services, null, null, null));
    }

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        request.setRemoteAddr("203.0.113.7");
        return request;
    }

    private MockHttpServletResponse run(MockHttpServletRequest request, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private Timer timer(String service, String method, String status) {
        return meters.find("gateway.requests").tag("service", service).tag("method", method).tag("status", status).timer();
    }

    private String onlyLogLine() {
        assertEquals(1, appender.list.size(), "exactly one access-log line per request");
        return appender.list.get(0).getFormattedMessage();
    }

    // ------------------------------------------------------------ logging

    @Test
    void writesOneStructuredLineWithAnonymousUserDash() throws Exception {
        run(request("GET", "/api/auth/login"), (req, res) -> { });

        String line = onlyLogLine();
        assertTrue(line.contains("method=GET"), line);
        assertTrue(line.contains("path=/api/auth/login"), line);
        assertTrue(line.contains("status=200"), line);
        assertTrue(line.contains("service=auth"), line);
        assertTrue(line.contains("ip=203.0.113.7"), line);
        assertTrue(line.contains("user=-"), line);
        assertTrue(line.matches(".*durationMs=\\d+.*"), line);
        assertEquals("gateway.access", appender.list.get(0).getLoggerName());
    }

    @Test
    void logsTheAuthenticatedUserSetByTheIdentityFilterDuringTheRequest() throws Exception {
        run(request("GET", "/api/users/1"),
                (req, res) -> req.setAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE, "user-42"));

        assertTrue(onlyLogLine().contains("user=user-42"));
    }

    @Test
    void neverLogsQueryStringHeadersOrBody() throws Exception {
        MockHttpServletRequest request = request("POST", "/api/auth/login");
        request.setQueryString("token=QUERY_SECRET");
        request.addParameter("token", "QUERY_SECRET");
        request.addHeader("Authorization", "Bearer HEADER_SECRET");
        request.addHeader("Cookie", "session=COOKIE_SECRET");
        request.setContent("password=BODY_SECRET".getBytes());

        run(request, (req, res) -> { });

        String line = onlyLogLine();
        for (String secret : List.of("QUERY_SECRET", "HEADER_SECRET", "COOKIE_SECRET", "BODY_SECRET")) {
            assertFalse(line.contains(secret), secret + " leaked into: " + line);
        }
    }

    @Test
    void logsTheStatusTheChainSet() throws Exception {
        run(request("GET", "/api/content/x"), (req, res) -> ((MockHttpServletResponse) res).setStatus(503));

        assertTrue(onlyLogLine().contains("status=503"));
    }

    // ------------------------------------------------------------ metrics

    @Test
    void recordsOneTimerWithServiceMethodAndStatusTags() throws Exception {
        run(request("POST", "/api/auth/register"), (req, res) -> ((MockHttpServletResponse) res).setStatus(201));

        Timer timer = timer("auth", "POST", "201");
        assertNotNull(timer);
        assertEquals(1, timer.count());
        assertTrue(timer.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS) >= 0);
    }

    @Test
    void repeatedRequestsAccumulateInTheSameTimer() throws Exception {
        for (int i = 0; i < 3; i++) {
            run(request("GET", "/api/users/" + i), (req, res) -> { });
        }

        assertEquals(3, timer("users", "GET", "200").count());
        assertEquals(3, appender.list.size());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/api/auth/login      | auth",
            "/api/users/123/items | users",
            "/api/content/a/b/c   | content",
            "/api/auth            | auth",
            "/api/auth/           | auth",
            "/api/unknown/x       | other",
            "/api/AUTH/login      | other",
            "/api/                | other",
            "/api                 | other",
            "/api//x              | other",
            "/health              | other",
            "/                    | other",
            "/prometheus          | other",
            "/xapi/auth/login     | other"
    })
    void serviceTagIsTheFirstSegmentAfterApiOrOther(String uri, String expectedService) throws Exception {
        run(request("GET", uri.trim()), (req, res) -> { });

        assertNotNull(timer(expectedService, "GET", "200"), "expected service tag " + expectedService + " for " + uri);
    }

    @Test
    void metricCardinalityStaysBoundedForArbitraryPaths() throws Exception {
        for (int i = 0; i < 500; i++) {
            run(request("GET", "/api/random-" + i + "/x"), (req, res) -> { });
            run(request("GET", "/totally/other/" + i), (req, res) -> { });
        }

        assertEquals(1, meters.find("gateway.requests").timers().size());
        assertEquals(1000, timer("other", "GET", "200").count());
    }

    @ParameterizedTest
    @CsvSource({"GET,GET", "POST,POST", "PUT,PUT", "PATCH,PATCH", "DELETE,DELETE", "HEAD,HEAD", "OPTIONS,OPTIONS",
            "TRACE,OTHER", "PROPFIND,OTHER", "PURGE,OTHER", "get,OTHER"})
    void unknownHttpMethodsCollapseIntoOther(String method, String expectedTag) throws Exception {
        run(request(method, "/api/auth/x"), (req, res) -> { });

        assertNotNull(timer("auth", expectedTag, "200"), method);
    }

    @Test
    void noConfiguredServicesMeansEverythingIsOther() throws Exception {
        filter = filterFor(List.of());

        run(request("GET", "/api/auth/login"), (req, res) -> { });

        assertNotNull(timer("other", "GET", "200"));
        assertNull(timer("auth", "GET", "200"));
    }

    // ------------------------------------------------------------ failures

    @Test
    void stillRecordsLogAndMetricWhenTheChainThrowsAndPropagatesTheException() {
        IllegalStateException boom = new IllegalStateException("boom");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> run(request("GET", "/api/users/9"), (req, res) -> {
                    throw boom;
                }));

        assertSame(boom, thrown);
        assertEquals(1, appender.list.size());
        assertNotNull(timer("users", "GET", "200"));       // status is whatever the response had at that point
    }

    @Test
    void durationCoversSlowDownstreamWork() throws Exception {
        run(request("GET", "/api/users/slow"), (req, res) -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        Timer timer = timer("users", "GET", "200");
        assertTrue(timer.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS) >= 40);
        assertTrue(onlyLogLine().matches(".*durationMs=(\\d{2,}).*"));
    }
}

package com.bit_rhythm.gateway.filter;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CorrelationIdFilterTest {

    private static final String UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private record Result(String responseHeader, String downstreamHeader, Object attribute, String mdcInsideChain,
                          HttpServletRequest seen) {
    }

    private Result run(String suppliedHeader) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/x");
        if (suppliedHeader != null) {
            request.addHeader(CorrelationIdFilter.HEADER, suppliedHeader);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        AtomicReference<String> mdc = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            seen.set((HttpServletRequest) req);
            mdc.set(MDC.get("correlationId"));
        });

        return new Result(response.getHeader(CorrelationIdFilter.HEADER),
                seen.get().getHeader(CorrelationIdFilter.HEADER), request.getAttribute(CorrelationIdFilter.ATTRIBUTE),
                mdc.get(), seen.get());
    }

    @Test
    void generatesAUuidWhenNoHeaderIsSent() throws Exception {
        Result result = run(null);

        assertTrue(result.responseHeader().matches(UUID_PATTERN), result.responseHeader());
        assertEquals(result.responseHeader(), result.downstreamHeader());
        assertEquals(result.responseHeader(), result.attribute());
        assertEquals(result.responseHeader(), result.mdcInsideChain());
    }

    @Test
    void generatedIdsAreUniquePerRequest() throws Exception {
        assertNotEquals(run(null).responseHeader(), run(null).responseHeader());
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "a.b-c_d:e", "0123456789", "a", "req:42.7"})
    void safeSuppliedIdsAreKeptEverywhere(String id) throws Exception {
        Result result = run(id);

        assertEquals(id, result.responseHeader());
        assertEquals(id, result.downstreamHeader());
        assertEquals(id, result.attribute());
        assertEquals(id, result.mdcInsideChain());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "has space", "new\nline", "tab\there", "semi;colon", "slash/id", "quote\"id",
            "<script>", "ünïcode", "id,comma", "a=b"})
    void unsafeSuppliedIdsAreReplacedByAFreshUuid(String id) throws Exception {
        Result result = run(id);

        assertNotEquals(id, result.responseHeader());
        assertTrue(result.responseHeader().matches(UUID_PATTERN), result.responseHeader());
        assertEquals(result.responseHeader(), result.downstreamHeader());
    }

    @Test
    void idOfExactly128CharsIsKept() throws Exception {
        String boundary = "A".repeat(128);

        assertEquals(boundary, run(boundary).responseHeader());
    }

    @Test
    void idLongerThan128CharsIsReplaced() throws Exception {
        String tooLong = "a".repeat(129);

        Result result = run(tooLong);

        assertNotEquals(tooLong, result.responseHeader());
        assertTrue(result.responseHeader().matches(UUID_PATTERN));
    }

    @Test
    void downstreamSeesExactlyOneHeaderValue() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader(CorrelationIdFilter.HEADER, "first");
        request.addHeader(CorrelationIdFilter.HEADER, "second");
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> seen.set((HttpServletRequest) req));

        List<String> values = Collections.list(seen.get().getHeaders(CorrelationIdFilter.HEADER));
        assertEquals(1, values.size());
    }

    @Test
    void headerNameCaseDoesNotMatter() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader("x-correlation-id", "lower-case-id");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertEquals("lower-case-id", response.getHeader(CorrelationIdFilter.HEADER));
    }

    @Test
    void mdcIsClearedAfterTheRequest() throws Exception {
        run("scoped-id");
        assertNull(MDC.get("correlationId"));
    }

    @Test
    void mdcIsClearedEvenWhenTheChainThrows() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");

        assertThrows(IllegalStateException.class, () -> filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> {
                    throw new IllegalStateException("downstream failure");
                }));

        assertNull(MDC.get("correlationId"));
    }

    @Test
    void responseHeaderIsSetBeforeTheChainRunsSoErrorsStillCarryIt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader(CorrelationIdFilter.HEADER, "early");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> insideChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) ->
                insideChain.set(((MockHttpServletResponse) res).getHeader(CorrelationIdFilter.HEADER)));

        assertEquals("early", insideChain.get());
    }
}

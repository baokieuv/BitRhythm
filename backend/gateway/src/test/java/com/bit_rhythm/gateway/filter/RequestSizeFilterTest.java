package com.bit_rhythm.gateway.filter;

import com.bit_rhythm.gateway.config.GatewayProperties;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RequestSizeFilterTest {

    private static RequestSizeFilter filter(long max) {
        return new RequestSizeFilter(new GatewayProperties("key", max, null, null, null, null));
    }

    private static byte[] bytes(int n) {
        return "x".repeat(n).getBytes(StandardCharsets.UTF_8);
    }

    /** Request whose Content-Length is unknown (chunked upload). */
    private static MockHttpServletRequest chunked(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/items") {
            @Override
            public int getContentLength() {
                return -1;
            }

            @Override
            public long getContentLengthLong() {
                return -1L;
            }
        };
        request.addHeader("Transfer-Encoding", "chunked");
        request.setContent(body);
        return request;
    }

    private static MockHttpServletRequest withLength(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/items");
        request.setContent(body);
        return request;
    }

    // ------------------------------------------------------------ declared Content-Length

    @Test
    void bodyExactlyAtTheLimitPassesAndIsFullyReadable() throws Exception {
        AtomicReference<byte[]> received = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(withLength(bytes(4)), response,
                (req, res) -> received.set(req.getInputStream().readAllBytes()));

        assertEquals(4, received.get().length);
        assertEquals(200, response.getStatus());
    }

    @Test
    void oneByteOverTheLimitIsRejectedBeforeTheChainRuns() throws Exception {
        AtomicBoolean chainCalled = new AtomicBoolean();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(withLength(bytes(5)), response, (req, res) -> chainCalled.set(true));

        assertFalse(chainCalled.get());
        assertEquals(413, response.getStatus());
    }

    @Test
    void requestWithoutBodyPasses() throws Exception {
        AtomicBoolean chainCalled = new AtomicBoolean();
        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/api/items");

        filter(1).doFilter(get, new MockHttpServletResponse(), (req, res) -> chainCalled.set(true));

        assertTrue(chainCalled.get());
    }

    @Test
    void emptyBodyPasses() throws Exception {
        AtomicBoolean chainCalled = new AtomicBoolean();

        filter(1).doFilter(withLength(new byte[0]), new MockHttpServletResponse(), (req, res) -> chainCalled.set(true));

        assertTrue(chainCalled.get());
    }

    @Test
    void rejectionIsProblemJsonWithCorrelationId() throws Exception {
        MockHttpServletRequest request = withLength(bytes(10));
        request.setRequestURI("/api/items");
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-413");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(request, response, (req, res) -> fail("must not reach the chain"));

        assertEquals("application/problem+json", response.getContentType().split(";")[0]);
        String body = response.getContentAsString();
        assertEquals(413, (int) JsonPath.read(body, "$.status"));
        assertEquals("Request body exceeds the configured limit", JsonPath.read(body, "$.detail"));
        assertEquals("corr-413", JsonPath.read(body, "$.correlationId"));
        assertEquals("/api/items", JsonPath.read(body, "$.instance"));
    }

    // ------------------------------------------------------------ streaming (chunked / lying clients)

    @Test
    void chunkedBodyAtTheLimitIsAllowed() throws Exception {
        AtomicReference<byte[]> received = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(chunked(bytes(4)), response, (req, res) -> received.set(req.getInputStream().readAllBytes()));

        assertEquals(4, received.get().length);
        assertEquals(200, response.getStatus());
    }

    @Test
    void chunkedBodyOverTheLimitFailsWhileReadingAndBecomes413() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(chunked(bytes(5)), response, (req, res) -> req.getInputStream().readAllBytes());

        assertEquals(413, response.getStatus());
        assertTrue(response.getContentAsString().contains("Request body exceeds"));
    }

    @Test
    void lyingContentLengthCannotBypassTheLimit() throws Exception {
        MockHttpServletRequest liar = new MockHttpServletRequest("POST", "/api/items") {
            @Override
            public long getContentLengthLong() {
                return 1L;                      // claims 1 byte...
            }
        };
        liar.setContent(bytes(50));              // ...sends 50
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(liar, response, (req, res) -> req.getInputStream().readAllBytes());

        assertEquals(413, response.getStatus());
    }

    @Test
    void byteCountingAccumulatesAcrossSeparateReads() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean firstReadOk = new AtomicBoolean();

        filter(5).doFilter(chunked(bytes(6)), response, (req, res) -> {
            ServletInputStream in = req.getInputStream();
            byte[] buffer = new byte[3];
            assertEquals(3, in.read(buffer, 0, 3));
            firstReadOk.set(true);
            in.read(buffer, 0, 3);              // total 6 > 5
        });

        assertTrue(firstReadOk.get());
        assertEquals(413, response.getStatus());
    }

    @Test
    void singleByteReadIsCountedToo() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Integer> successfulReads = new AtomicReference<>(0);

        filter(3).doFilter(chunked(bytes(4)), response, (req, res) -> {
            ServletInputStream in = req.getInputStream();
            for (int i = 0; i < 4; i++) {
                in.read();
                successfulReads.set(i + 1);
            }
        });

        assertEquals(3, successfulReads.get());      // the 4th byte is the one that trips the limit
        assertEquals(413, response.getStatus());
    }

    @Test
    void readerBasedAccessIsLimitedAsWell() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(chunked(bytes(10)), response, (req, res) -> {
            BufferedReader reader = req.getReader();
            reader.readLine();
        });

        assertEquals(413, response.getStatus());
    }

    @Test
    void readingPastTheEndOfAnAllowedBodyReturnsMinusOneNotAnError() throws Exception {
        AtomicReference<Integer> afterEnd = new AtomicReference<>();

        filter(4).doFilter(chunked(bytes(4)), new MockHttpServletResponse(), (req, res) -> {
            ServletInputStream in = req.getInputStream();
            in.readAllBytes();
            afterEnd.set(in.read());
        });

        assertEquals(-1, afterEnd.get());
    }

    @Test
    void streamStateIsDelegated() throws Exception {
        AtomicBoolean finishedAfterRead = new AtomicBoolean();

        filter(10).doFilter(chunked(bytes(3)), new MockHttpServletResponse(), (req, res) -> {
            ServletInputStream in = req.getInputStream();
            in.readAllBytes();
            finishedAfterRead.set(in.isFinished());
        });

        assertTrue(finishedAfterRead.get());
    }

    @Test
    void chainSeesTheSameResponseObject() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<Object> seen = new AtomicReference<>();

        filter(4).doFilter(withLength(bytes(1)), response, (req, res) -> seen.set(res));

        assertSame(response, seen.get());
    }

    // ------------------------------------------------------------ exception handling around the chain

    @Test
    void tooLargeWrappedInAServletExceptionIsStill413() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(withLength(bytes(1)), response, (req, res) -> {
            throw new ServletException("proxy failed", new RequestTooLargeException());
        });

        assertEquals(413, response.getStatus());
    }

    @Test
    void tooLargeWrappedInARuntimeExceptionIsStill413() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(4).doFilter(withLength(bytes(1)), response, (req, res) -> {
            throw new IllegalStateException(new IOException(new RequestTooLargeException()));
        });

        assertEquals(413, response.getStatus());
    }

    @Test
    void unrelatedFailuresAreRethrownUntouched() throws UnsupportedEncodingException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        IOException io = new IOException("connection reset");

        IOException thrown = assertThrows(IOException.class, () -> filter(4).doFilter(withLength(bytes(1)), response,
                (req, res) -> {
                    throw io;
                }));

        assertSame(io, thrown);
        assertEquals(200, response.getStatus());
        assertEquals("", response.getContentAsString());
    }

    @Test
    void unrelatedRuntimeExceptionsAreRethrown() {
        assertThrows(IllegalArgumentException.class, () -> filter(4).doFilter(withLength(bytes(1)),
                new MockHttpServletResponse(), (req, res) -> {
                    throw new IllegalArgumentException("bug");
                }));
    }

    @Test
    void ifTheResponseIsAlreadyCommittedTheExceptionPropagatesInsteadOfWritingA413() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestTooLargeException tooLarge = new RequestTooLargeException();

        RequestTooLargeException thrown = assertThrows(RequestTooLargeException.class,
                () -> filter(4).doFilter(withLength(bytes(1)), response, (req, res) -> {
                    res.getWriter().write("already streaming");
                    res.flushBuffer();
                    throw tooLarge;
                }));

        assertSame(tooLarge, thrown);
        assertEquals("already streaming", response.getContentAsString());
        assertEquals(200, response.getStatus());
    }

    @Test
    void wrappedRequestIsUsedByTheChainNotTheOriginal() throws Exception {
        MockHttpServletRequest original = withLength(bytes(1));
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();

        filter(4).doFilter(original, new MockHttpServletResponse(), (req, res) -> seen.set((HttpServletRequest) req));

        assertNotSame(original, seen.get());
    }
}

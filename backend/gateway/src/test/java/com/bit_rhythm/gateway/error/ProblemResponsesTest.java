package com.bit_rhythm.gateway.error;

import com.bit_rhythm.gateway.filter.CorrelationIdFilter;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ProblemResponsesTest {

    private static MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        return request;
    }

    private static String write(MockHttpServletRequest request, MockHttpServletResponse response,
                                HttpStatus status, String detail) throws Exception {
        ProblemResponses.write(request, response, status, detail);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void writesAnRfc9457BodyWithAllStandardMembers() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        String body = write(request("/api/users/1"), response, HttpStatus.NOT_FOUND, "no such user");

        assertEquals("about:blank", JsonPath.read(body, "$.type"));
        assertEquals("Not Found", JsonPath.read(body, "$.title"));
        assertEquals(404, (int) JsonPath.read(body, "$.status"));
        assertEquals("no such user", JsonPath.read(body, "$.detail"));
        assertEquals("/api/users/1", JsonPath.read(body, "$.instance"));
    }

    @Test
    void setsStatusContentTypeAndExactContentLength() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        write(request("/x"), response, HttpStatus.TOO_MANY_REQUESTS, "slow down");

        assertEquals(429, response.getStatus());
        assertEquals("application/problem+json", response.getContentType().split(";")[0]);
        assertEquals("UTF-8", response.getCharacterEncoding());
        assertEquals(response.getContentAsByteArray().length, response.getContentLength());
    }

    @Test
    void includesCorrelationIdWhenPresentAndOmitsItOtherwise() throws Exception {
        MockHttpServletRequest withId = request("/x");
        withId.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-123");
        String with = write(withId, new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, "d");
        String without = write(request("/x"), new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, "d");

        assertEquals("corr-123", JsonPath.read(with, "$.correlationId"));
        assertFalse(without.contains("correlationId"));
    }

    @Test
    void escapesQuotesBackslashesAndControlCharactersSoTheJsonStaysValid() throws Exception {
        String nasty = "quote\" backslash\\ newline\n return\r tab\t bell\u0007 nul\u0000 end";

        String body = write(request("/x"), new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, nasty);

        assertEquals(nasty, JsonPath.read(body, "$.detail"));         // parses and round-trips exactly
        assertTrue(body.contains("\\u0007"));
        assertTrue(body.contains("\\u0000"));
        assertFalse(body.contains("\n"));                              // no raw line break inside the JSON
    }

    @Test
    void escapesTheRequestUriToo() throws Exception {
        String body = write(request("/api/a\"b\\c"), new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, "d");
        assertEquals("/api/a\"b\\c", JsonPath.read(body, "$.instance"));
    }

    @Test
    void escapesTheCorrelationId() throws Exception {
        MockHttpServletRequest request = request("/x");
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, "id\"with\"quotes");

        String body = write(request, new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, "d");

        assertEquals("id\"with\"quotes", JsonPath.read(body, "$.correlationId"));
    }

    @Test
    void nonAsciiTextIsWrittenAsUtf8() throws Exception {
        String detail = "Lỗi: không tìm thấy — ✓";

        String body = write(request("/x"), new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, detail);

        assertEquals(detail, JsonPath.read(body, "$.detail"));
    }

    @Test
    void emptyDetailIsAValidEmptyString() throws Exception {
        String body = write(request("/x"), new MockHttpServletResponse(), HttpStatus.BAD_REQUEST, "");
        assertEquals("", JsonPath.read(body, "$.detail"));
    }

    @Test
    void doesNothingWhenTheResponseIsAlreadyCommitted() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.getWriter().write("partial");
        response.flushBuffer();
        assertTrue(response.isCommitted());

        ProblemResponses.write(request("/x"), response, HttpStatus.BAD_GATEWAY, "late");

        assertEquals("partial", response.getContentAsString());
        assertEquals(200, response.getStatus());
    }

    @Test
    void discardsAnythingBufferedBeforeTheError() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.getOutputStream().write("half a response".getBytes(StandardCharsets.UTF_8));

        String body = write(request("/x"), response, HttpStatus.BAD_GATEWAY, "boom");

        assertFalse(body.contains("half a response"));
        assertEquals("boom", JsonPath.read(body, "$.detail"));
    }

    @Test
    void reasonPhraseFollowsTheStatus() throws Exception {
        for (HttpStatus status : new HttpStatus[]{HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN,
                HttpStatus.PAYLOAD_TOO_LARGE, HttpStatus.GATEWAY_TIMEOUT}) {
            String body = write(request("/x"), new MockHttpServletResponse(), status, "d");
            assertEquals(status.getReasonPhrase(), JsonPath.read(body, "$.title"));
            assertEquals(status.value(), (int) JsonPath.read(body, "$.status"));
        }
    }
}

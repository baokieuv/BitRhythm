package com.bit_rhythm.gateway.error;

import com.bit_rhythm.gateway.filter.CorrelationIdFilter;
import com.bit_rhythm.gateway.filter.RequestTooLargeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.ServletWebRequest;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

/** Maps every kind of upstream failure to the right status without leaking internals. */
class GatewayExceptionHandlerTest {

    private GatewayExceptionHandler handler;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        handler = new GatewayExceptionHandler();
        request = new MockHttpServletRequest("GET", "/api/items");
        request.setRequestURI("/api/items");
    }

    private ProblemDetail assertProblem(Exception exception, int status, String detail) {
        ResponseEntity<Object> response = handler.handleUnexpected(exception, request);
        assertEquals(status, response.getStatusCode().value(), exception.toString());
        ProblemDetail body = (ProblemDetail) response.getBody();
        assertNotNull(body);
        assertEquals(detail, body.getDetail());
        assertEquals(status, body.getStatus());
        assertEquals(HttpStatus.valueOf(status).getReasonPhrase(), body.getTitle());
        return body;
    }

    // ------------------------------------------------------------ 413

    @Test
    void requestTooLargeIs413() {
        assertProblem(new RequestTooLargeException(), 413, "Request body exceeds the configured limit");
    }

    @Test
    void requestTooLargeWrappedByTheProxyIsStill413() {
        assertProblem(new ServletException(new ResourceAccessException("I/O", new RequestTooLargeException())),
                413, "Request body exceeds the configured limit");
    }

    @Test
    void requestTooLargeWinsOverTimeoutAndIoExceptionInTheSameChain() {
        // RequestTooLargeException is itself an IOException and here also carries a timeout cause:
        // the most specific mapping (413) must be chosen.
        RequestTooLargeException tooLarge = new RequestTooLargeException();
        tooLarge.initCause(new SocketTimeoutException("slow client"));

        assertProblem(new RuntimeException(tooLarge), 413, "Request body exceeds the configured limit");
    }

    // ------------------------------------------------------------ 503

    @Test
    void openCircuitBreakerIs503() {
        CircuitBreaker breaker = CircuitBreaker.ofDefaults("auth-service");
        breaker.transitionToOpenState();
        CallNotPermittedException open = CallNotPermittedException.createCallNotPermittedException(breaker);

        assertProblem(open, 503, "Upstream service is temporarily unavailable");
    }

    @Test
    void openCircuitBreakerWrappedInOtherExceptionsIsStill503() {
        CircuitBreaker breaker = CircuitBreaker.ofDefaults("auth-service");
        breaker.transitionToOpenState();

        assertProblem(new ServletException(CallNotPermittedException.createCallNotPermittedException(breaker)),
                503, "Upstream service is temporarily unavailable");
    }

    // ------------------------------------------------------------ 504

    @Test
    void socketTimeoutIs504() {
        assertProblem(new SocketTimeoutException("Read timed out"), 504, "Upstream service timed out");
    }

    @Test
    void httpClientTimeoutIs504() {
        assertProblem(new HttpTimeoutException("request timed out"), 504, "Upstream service timed out");
    }

    @Test
    void concurrentTimeoutIs504() {
        assertProblem(new TimeoutException("limiter"), 504, "Upstream service timed out");
    }

    @Test
    void timeoutWrappedByRestClientIs504() {
        assertProblem(new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out")),
                504, "Upstream service timed out");
    }

    @Test
    void timeoutIsCheckedBeforeConnectionFailure() {
        // a connect timeout carries both signals; clients should see a timeout
        ConnectException connect = new ConnectException("connect timed out");
        connect.initCause(new SocketTimeoutException("connect timed out"));
        assertProblem(connect, 504, "Upstream service timed out");
    }

    // ------------------------------------------------------------ 502

    @Test
    void connectionRefusedIs502Unreachable() {
        assertProblem(new ConnectException("Connection refused"), 502, "Upstream service is unreachable");
    }

    @Test
    void unknownHostIs502Unreachable() {
        assertProblem(new UnknownHostException("auth-service"), 502, "Upstream service is unreachable");
    }

    @Test
    void noRouteToHostIs502Unreachable() {
        assertProblem(new NoRouteToHostException("no route"), 502, "Upstream service is unreachable");
    }

    @Test
    void connectionFailureWrappedByRestClientIs502() {
        assertProblem(new ResourceAccessException("I/O", new ConnectException("refused")),
                502, "Upstream service is unreachable");
    }

    @Test
    void otherIoFailuresAre502UpstreamRequestFailed() {
        assertProblem(new IOException("connection reset by peer"), 502, "Upstream request failed");
    }

    @Test
    void genericRestClientExceptionIs502() {
        assertProblem(new RestClientException("boom"), 502, "Upstream request failed");
    }

    // ------------------------------------------------------------ 500

    @Test
    void anythingElseIs500InternalGatewayError() {
        assertProblem(new IllegalStateException("bug"), 500, "Internal gateway error");
        assertProblem(new NullPointerException(), 500, "Internal gateway error");
    }

    @Test
    void internalMessagesNeverLeakIntoTheResponse() {
        String secret = "jdbc:mysql://10.0.0.5:3306/secret-db password=hunter2";

        for (Exception e : new Exception[]{new IllegalStateException(secret), new ConnectException(secret),
                new SocketTimeoutException(secret), new IOException(secret)}) {
            ProblemDetail body = (ProblemDetail) handler.handleUnexpected(e, request).getBody();
            assertNotNull(body);
            assertFalse(String.valueOf(body.getDetail()).contains("hunter2"), e.getClass().getSimpleName());
            assertFalse(String.valueOf(body.getDetail()).contains("10.0.0.5"), e.getClass().getSimpleName());
            assertNull(body.getProperties());
        }
    }

    // ------------------------------------------------------------ correlation id

    @Test
    void correlationIdIsAddedWhenPresent() {
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-9");

        ProblemDetail body = assertProblem(new ConnectException(), 502, "Upstream service is unreachable");

        assertEquals("corr-9", body.getProperties().get("correlationId"));
    }

    @Test
    void correlationIdAlsoOnInternalErrors() {
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-10");

        ProblemDetail body = assertProblem(new RuntimeException("x"), 500, "Internal gateway error");

        assertEquals("corr-10", body.getProperties().get("correlationId"));
    }

    // ------------------------------------------------------------ standard Spring MVC errors

    @Test
    void standardMvcErrorsGetTheCorrelationIdToo() throws Exception {
        request.setAttribute(CorrelationIdFilter.ATTRIBUTE, "corr-11");

        ResponseEntity<Object> response = handler.handleException(
                new HttpRequestMethodNotSupportedException("TRACE"), new ServletWebRequest(request));

        assertEquals(405, response.getStatusCode().value());
        ProblemDetail body = (ProblemDetail) response.getBody();
        assertNotNull(body);
        assertEquals("corr-11", body.getProperties().get("correlationId"));
    }

    @Test
    void standardMvcErrorsWithoutCorrelationIdStillWork() throws Exception {
        ResponseEntity<Object> response = handler.handleException(
                new HttpMediaTypeNotSupportedException("unsupported"), new ServletWebRequest(request));

        assertEquals(415, response.getStatusCode().value());
        assertInstanceOf(ProblemDetail.class, response.getBody());
        ProblemDetail body = (ProblemDetail) response.getBody();
        assertTrue(body.getProperties() == null || !body.getProperties().containsKey("correlationId"));
    }
}

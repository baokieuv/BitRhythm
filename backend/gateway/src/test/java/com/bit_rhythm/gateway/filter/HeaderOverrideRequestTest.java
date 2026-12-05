package com.bit_rhythm.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class HeaderOverrideRequestTest {

    private static MockHttpServletRequest base() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader("X-Keep", "keep-1");
        request.addHeader("X-Keep", "keep-2");
        request.addHeader("X-Secret", "from-client");
        request.addHeader("Authorization", "Bearer t");
        return request;
    }

    @Test
    void emptyOverridesBehaveLikeTheOriginalRequest() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of(), Map.of());

        assertEquals("Bearer t", wrapped.getHeader("Authorization"));
        assertEquals(List.of("keep-1", "keep-2"), Collections.list(wrapped.getHeaders("X-Keep")));
        assertEquals(3, Collections.list(wrapped.getHeaderNames()).size());
    }

    @Test
    void removedHeaderIsInvisibleInEveryAccessor() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of("X-Secret"), Map.of());

        assertNull(wrapped.getHeader("X-Secret"));
        assertFalse(wrapped.getHeaders("X-Secret").hasMoreElements());
        assertFalse(Collections.list(wrapped.getHeaderNames()).contains("X-Secret"));
    }

    @Test
    void removalIsCaseInsensitiveInBothDirections() {
        HeaderOverrideRequest lowerRule = new HeaderOverrideRequest(base(), List.of("x-secret"), Map.of());
        HeaderOverrideRequest upperRule = new HeaderOverrideRequest(base(), List.of("X-SECRET"), Map.of());

        for (HeaderOverrideRequest wrapped : List.of(lowerRule, upperRule)) {
            assertNull(wrapped.getHeader("X-Secret"));
            assertNull(wrapped.getHeader("x-secret"));
            assertNull(wrapped.getHeader("X-SECRET"));
        }
    }

    @Test
    void multiValuedHeaderIsFullyRemoved() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of("X-Keep"), Map.of());

        assertNull(wrapped.getHeader("X-Keep"));
        assertFalse(wrapped.getHeaders("X-Keep").hasMoreElements());
    }

    @Test
    void addedHeaderIsVisibleInEveryAccessorCaseInsensitively() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of(), Map.of("X-New", "v"));

        assertEquals("v", wrapped.getHeader("X-New"));
        assertEquals("v", wrapped.getHeader("x-new"));
        assertEquals(List.of("v"), Collections.list(wrapped.getHeaders("X-NEW")));
        assertTrue(Collections.list(wrapped.getHeaderNames()).contains("X-New"));
    }

    @Test
    void addedHeaderReplacesAClientSuppliedOneWithTheSameName() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of(), Map.of("X-Secret", "trusted"));

        assertEquals("trusted", wrapped.getHeader("X-Secret"));
        assertEquals(List.of("trusted"), Collections.list(wrapped.getHeaders("X-Secret")));
    }

    @Test
    void removeAndSetOfTheSameNameKeepsOnlyTheTrustedValueAndOneName() {
        // This is how CorrelationIdFilter / IdentityHeadersFilter use it.
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader("x-user-id", "attacker");

        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(request, List.of("X-User-Id"), Map.of("X-User-Id", "42"));

        assertEquals("42", wrapped.getHeader("x-user-id"));
        assertEquals(List.of("42"), Collections.list(wrapped.getHeaders("X-User-Id")));
        List<String> names = Collections.list(wrapped.getHeaderNames());
        assertEquals(1, names.stream().filter(n -> n.equalsIgnoreCase("X-User-Id")).count(), names.toString());
        assertFalse(names.contains("x-user-id"));
    }

    @Test
    void removeWithoutReplacementWhenNothingTrustedMeansHeaderDisappears() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        request.addHeader("X-User-Id", "attacker");

        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(request, List.of("X-User-Id"), Map.of());

        assertNull(wrapped.getHeader("X-User-Id"));
    }

    @Test
    void untouchedHeadersAreStillAvailable() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of("X-Secret"), Map.of("X-New", "v"));

        assertEquals("Bearer t", wrapped.getHeader("Authorization"));
        assertEquals(List.of("keep-1", "keep-2"), Collections.list(wrapped.getHeaders("X-Keep")));
        List<String> names = Collections.list(wrapped.getHeaderNames());
        assertTrue(names.contains("Authorization"));
        assertTrue(names.contains("X-Keep"));
        assertTrue(names.contains("X-New"));
        assertEquals(3, names.size());
    }

    @Test
    void unknownHeaderIsNull() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(base(), List.of(), Map.of());
        assertNull(wrapped.getHeader("X-Missing"));
        assertFalse(wrapped.getHeaders("X-Missing").hasMoreElements());
    }

    @Test
    void requestWithNoHeadersAtAllWorks() {
        HeaderOverrideRequest wrapped = new HeaderOverrideRequest(
                new MockHttpServletRequest("GET", "/x"), List.of("A"), Map.of("B", "1"));

        assertEquals(List.of("B"), Collections.list(wrapped.getHeaderNames()));
    }
}

package com.bit_rhythm.gateway.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Trust boundary: X-User-Id / X-User-Roles from the client must never reach upstream services;
 * only values derived from a verified JWT may.
 */
class IdentityHeadersFilterTest {

    private static final String UID = IdentityHeadersFilter.USER_ID_HEADER;
    private static final String ROLES = IdentityHeadersFilter.ROLES_HEADER;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static Jwt jwt(String subject) {
        Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "RS256").claim("marker", "x");
        if (subject != null) {
            builder.subject(subject);
        }
        return builder.build();
    }

    private static JwtAuthenticationToken authenticated(String subject, String... authorities) {
        return new JwtAuthenticationToken(jwt(subject),
                java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).map(a -> (GrantedAuthority) a).toList());
    }

    private static MockHttpServletRequest spoofed() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/items");
        request.addHeader(UID, "attacker");
        request.addHeader(ROLES, "ADMIN");
        request.addHeader("X-Other", "untouched");
        request.addHeader("Authorization", "Bearer abc");
        return request;
    }

    private record Out(HttpServletRequest seen, MockHttpServletRequest original, int chainCalls) {
        String header(String name) {
            return seen.getHeader(name);
        }
    }

    private static Out run(String rolePrefix, MockHttpServletRequest request) throws Exception {
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        new IdentityHeadersFilter(rolePrefix).doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            seen.set((HttpServletRequest) req);
            calls.incrementAndGet();
        });
        return new Out(seen.get(), request, calls.get());
    }

    private static Out run(MockHttpServletRequest request) throws Exception {
        return run("ROLE_", request);
    }

    // ------------------------------------------------------------ nothing trusted -> everything dropped

    @Test
    void anonymousRequestHasSpoofedIdentityHeadersRemoved() throws Exception {
        Out out = run(spoofed());

        assertNull(out.header(UID));
        assertNull(out.header(ROLES));
        assertNull(out.original().getAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE));
        assertEquals(1, out.chainCalls());
    }

    @Test
    void anonymousAuthenticationTokenIsNotAnIdentity() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));

        Out out = run(spoofed());

        assertNull(out.header(UID));
        assertNull(out.header(ROLES));
    }

    @Test
    void nonJwtAuthenticationIsNotTrustedEvenWhenAuthenticated() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "basic-user", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        Out out = run(spoofed());

        assertNull(out.header(UID));
        assertNull(out.header(ROLES));
    }

    @Test
    void jwtTokenThatIsNotAuthenticatedIsNotTrusted() throws Exception {
        JwtAuthenticationToken token = authenticated("user-1", "ROLE_ADMIN");
        token.setAuthenticated(false);
        SecurityContextHolder.getContext().setAuthentication(token);

        Out out = run(spoofed());

        assertNull(out.header(UID));
        assertNull(out.header(ROLES));
        assertNull(out.original().getAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE));
    }

    // ------------------------------------------------------------ verified JWT

    @Test
    void verifiedJwtInjectsUserIdAndRolesAndOverridesSpoofedValues() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("user-42", "ROLE_USER"));

        Out out = run(spoofed());

        assertEquals("user-42", out.header(UID));
        assertEquals("USER", out.header(ROLES));
        assertEquals("user-42", out.original().getAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE));
    }

    @Test
    void spoofedMultiValueHeadersAreReplacedByExactlyOneTrustedValue() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("user-1", "ROLE_USER"));
        MockHttpServletRequest request = spoofed();
        request.addHeader(UID, "second-attacker");
        request.addHeader(ROLES, "SUPER");

        Out out = run(request);

        assertEquals(List.of("user-1"), Collections.list(out.seen().getHeaders(UID)));
        assertEquals(List.of("USER"), Collections.list(out.seen().getHeaders(ROLES)));
    }

    @Test
    void unrelatedHeadersPassThrough() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("user-1", "ROLE_USER"));

        Out out = run(spoofed());

        assertEquals("untouched", out.header("X-Other"));
        assertEquals("Bearer abc", out.header("Authorization"));
    }

    @Test
    void multipleRolesAreJoinedWithCommasInOrder() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u", "ROLE_ADMIN", "ROLE_USER", "ROLE_EDITOR"));

        assertEquals("ADMIN,USER,EDITOR", run(spoofed()).header(ROLES));
    }

    @Test
    void rolePrefixIsStrippedExactlyOnce() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u", "ROLE_ROLE_X"));

        assertEquals("ROLE_X", run(spoofed()).header(ROLES));
    }

    @Test
    void authoritiesWithoutThePrefixAreKeptAsIs() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u", "SCOPE_read", "ROLE_USER"));

        assertEquals("SCOPE_read,USER", run(spoofed()).header(ROLES));
    }

    @Test
    void emptyPrefixStripsNothing() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u", "ROLE_ADMIN"));

        assertEquals("ROLE_ADMIN", run("", spoofed()).header(ROLES));
    }

    @Test
    void jwtWithoutAuthoritiesGetsNoRolesHeaderAndSpoofedOneIsStillDropped() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("user-7"));

        Out out = run(spoofed());

        assertEquals("user-7", out.header(UID));
        assertNull(out.header(ROLES));
    }

    // ------------------------------------------------------------ header-injection guards on role values

    @Test
    void rolesContainingCommasWhitespaceControlOrNonAsciiCharsAreDropped() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u",
                "ROLE_good", "ROLE_a,b", "ROLE_new\nline", "ROLE_tab\there", "ROLE_ünï", "ROLE_"));

        // "ROLE_" strips to "" which fails the 1..256 pattern; "a,b" would let a role smuggle another role
        assertEquals("good", run(spoofed()).header(ROLES));
    }

    @Test
    void ifEveryRoleIsUnsafeNoRolesHeaderIsSent() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u", "ROLE_a,b"));

        assertNull(run(spoofed()).header(ROLES));
    }

    @Test
    void roleWithASpaceIsAllowedBecauseSpaceIsPrintable() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("u", "ROLE_super admin"));

        assertEquals("super admin", run(spoofed()).header(ROLES));
    }

    @Test
    void roleLongerThan256CharsIsDropped() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(
                authenticated("u", "ROLE_" + "a".repeat(256), "ROLE_" + "b".repeat(257)));

        assertEquals("a".repeat(256), run(spoofed()).header(ROLES));
    }

    // ------------------------------------------------------------ header-injection guards on the subject

    @Test
    void subjectWithNewlineIsNotInjectedAndSpoofedValueIsStillRemoved() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("bad\nsubject", "ROLE_USER"));

        Out out = run(spoofed());

        assertNull(out.header(UID));
        assertNull(out.original().getAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE));
        assertEquals("USER", out.header(ROLES));       // roles are independent of the subject check
    }

    @Test
    void missingSubjectMeansNoUserIdHeader() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated(null, "ROLE_USER"));

        Out out = run(spoofed());

        assertNull(out.header(UID));
        assertNull(out.original().getAttribute(IdentityHeadersFilter.USER_ID_ATTRIBUTE));
    }

    @Test
    void subjectLengthBoundaries() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(authenticated("s".repeat(256), "ROLE_USER"));
        assertEquals("s".repeat(256), run(spoofed()).header(UID));

        SecurityContextHolder.getContext().setAuthentication(authenticated("s".repeat(257), "ROLE_USER"));
        assertNull(run(spoofed()).header(UID));

        SecurityContextHolder.getContext().setAuthentication(authenticated("", "ROLE_USER"));
        assertNull(run(spoofed()).header(UID));
    }

    @Test
    void typicalSubjectFormatsAreAccepted() throws Exception {
        for (String subject : List.of("42", "user@example.com", "auth0|abc123", "550e8400-e29b-41d4-a716-446655440000", "a b")) {
            SecurityContextHolder.getContext().setAuthentication(authenticated(subject, "ROLE_USER"));
            assertEquals(subject, run(spoofed()).header(UID), subject);
        }
    }

    @Test
    void subjectWithControlOrNonAsciiCharactersIsRejected() throws Exception {
        for (String subject : List.of("tab\there", "cr\rreturn", "nul\u0000", "dél", "emoji😀", "\u007f")) {
            SecurityContextHolder.getContext().setAuthentication(authenticated(subject, "ROLE_USER"));
            assertNull(run(spoofed()).header(UID), subject);
        }
    }
}

package com.bit_rhythm.auth_service.security;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.config.JwtProperties;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.token.JwtService;
import com.bit_rhythm.auth_service.token.SigningKeyService;
import com.bit_rhythm.auth_service.token.TokenClaims;
import com.bit_rhythm.auth_service.user.User;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class JwtAuthFilterTest {

    private static SigningKeyService keys;
    private static JwtService jwt;

    private JwtAuthFilter filter;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;
    private AtomicInteger chainCalls;
    private FilterChain chain;

    @BeforeAll
    static void init() {
        keys = new SigningKeyService(TestFixtures.signingProps());
        jwt = new JwtService(keys, new JwtProperties(Duration.ofMinutes(15), Duration.ofDays(14)), TestFixtures.signingProps());
    }

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        filter = new JwtAuthFilter(jwt);
        request = new MockHttpServletRequest("GET", "/api/auth/me");
        response = new MockHttpServletResponse();
        chainCalls = new AtomicInteger();
        chain = (req, res) -> chainCalls.incrementAndGet();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private Authentication run(String authorization) throws Exception {
        if (authorization != null) {
            request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        filter.doFilter(request, response, chain);
        assertEquals(1, chainCalls.get(), "the filter must always continue the chain");
        return SecurityContextHolder.getContext().getAuthentication();
    }

    private static Set<String> authorities(Authentication auth) {
        return auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    private String accessTokenForAdmin() {
        User user = TestFixtures.alice();
        Permission read = TestFixtures.permission(1L, "read:admin:users", 0);
        user.getRoles().add(TestFixtures.role(1L, "ADMIN", 500, read));
        return jwt.generateAccessToken(user);
    }

    /** Signs an arbitrary token with the real key, for edge cases the services never produce. */
    private String forged(String type, String subject, String audience, String clientId, String scopes) {
        var builder = Jwts.builder().header().keyId(keys.getActiveKeyId()).and()
                .issuer(TestFixtures.ISSUER).subject(subject)
                .expiration(Date.from(Instant.now().plusSeconds(300)));
        if (audience != null) builder.audience().add(audience);
        if (type != null) builder.claim(TokenClaims.TOKEN_TYPE, type);
        if (clientId != null) builder.claim(TokenClaims.CLIENT_ID, clientId);
        if (scopes != null) builder.claim(TokenClaims.SCOPE, scopes);
        return builder.signWith(keys.getSigningKey(), Jwts.SIG.RS256).compact();
    }

    // ------------------------------------------------------------ user access tokens

    @Test
    void validAccessTokenAuthenticatesAsAuthUserWithRolesAndPermissions() throws Exception {
        Authentication auth = run("Bearer " + accessTokenForAdmin());

        assertNotNull(auth);
        AuthUser principal = (AuthUser) auth.getPrincipal();
        assertEquals(42L, principal.id());
        assertEquals("alice@example.com", principal.email());
        assertEquals(List.of("ADMIN"), principal.roles());
        assertEquals(List.of("read:admin:users"), principal.permissions());
        assertEquals(Set.of("TOKEN_ACCESS", "ROLE_ADMIN", "read:admin:users"), authorities(auth));
        assertTrue(auth.isAuthenticated());
    }

    @Test
    void accessTokenWithoutRoleClaimsGetsOnlyTheTokenAuthority() throws Exception {
        Authentication auth = run("Bearer " + forged("access", "7", TestFixtures.USER_AUDIENCE, null, null));

        assertEquals(Set.of("TOKEN_ACCESS"), authorities(auth));
        assertEquals(List.of(), ((AuthUser) auth.getPrincipal()).roles());
    }

    @Test
    void permissionsAreCaseSensitiveAuthorities() throws Exception {
        Authentication auth = run("Bearer " + accessTokenForAdmin());
        assertTrue(authorities(auth).contains("read:admin:users"));
        assertFalse(authorities(auth).contains("READ:ADMIN:USERS"));
    }

    // ------------------------------------------------------------ service tokens

    @Test
    void serviceTokenForThisServiceAuthenticatesAsServicePrincipal() throws Exception {
        String token = jwt.generateServiceToken("orders", List.of("write:internal:role_assignments", "x"),
                List.of(TestFixtures.SELF_AUDIENCE)).value();

        Authentication auth = run("Bearer " + token);

        ServicePrincipal principal = (ServicePrincipal) auth.getPrincipal();
        assertEquals("orders", principal.clientId());
        assertEquals(List.of("write:internal:role_assignments", "x"), principal.scopes());
        assertEquals(Set.of("TOKEN_SERVICE", "write:internal:role_assignments", "x"), authorities(auth));
    }

    @Test
    void serviceTokenAddressedToAnotherServiceIsIgnored() throws Exception {
        String token = jwt.generateServiceToken("orders", List.of("a"), List.of("payments")).value();
        assertNull(run("Bearer " + token));
    }

    @Test
    void serviceTokenWithoutClientIdClaimFallsBackToSubject() throws Exception {
        Authentication auth = run("Bearer " + forged("service", "fallback-client", TestFixtures.SELF_AUDIENCE, null, "a b"));

        ServicePrincipal principal = (ServicePrincipal) auth.getPrincipal();
        assertEquals("fallback-client", principal.clientId());
        assertEquals(List.of("a", "b"), principal.scopes());
    }

    @Test
    void serviceTokenWithoutScopesHasOnlyTheTokenAuthority() throws Exception {
        Authentication auth = run("Bearer " + forged("service", "c", TestFixtures.SELF_AUDIENCE, "c", null));
        assertEquals(Set.of("TOKEN_SERVICE"), authorities(auth));
    }

    // ------------------------------------------------------------ rejected / ignored

    @Test
    void noAuthorizationHeaderStaysAnonymous() throws Exception {
        assertNull(run(null));
    }

    @Test
    void nonBearerSchemesStayAnonymous() throws Exception {
        assertNull(run("Basic dXNlcjpwYXNz"));
    }

    @Test
    void lowerCaseBearerSchemeIsNotAccepted() throws Exception {
        assertNull(run("bearer " + accessTokenForAdmin()));
    }

    @Test
    void garbageTokenStaysAnonymousAndDoesNotFailTheRequest() throws Exception {
        assertNull(run("Bearer not-a-jwt"));
        assertEquals(200, response.getStatus());
    }

    @Test
    void emptyBearerTokenStaysAnonymous() throws Exception {
        assertNull(run("Bearer "));
    }

    @Test
    void expiredTokenStaysAnonymous() throws Exception {
        var expired = new JwtService(keys, new JwtProperties(Duration.ofMinutes(-10), Duration.ofDays(1)), TestFixtures.signingProps());
        assertNull(run("Bearer " + expired.generateAccessToken(TestFixtures.alice())));
    }

    @Test
    void tokenSignedByAnAttackerStaysAnonymous() throws Exception {
        var attackerKeys = new SigningKeyService(TestFixtures.signingProps());
        var attacker = new JwtService(attackerKeys, new JwtProperties(Duration.ofMinutes(15), Duration.ofDays(1)), TestFixtures.signingProps());
        assertNull(run("Bearer " + attacker.generateAccessToken(TestFixtures.alice())));
    }

    @Test
    void accessTokenForAnotherAudienceStaysAnonymous() throws Exception {
        assertNull(run("Bearer " + forged("access", "7", "some-other-api", null, null)));
    }

    @Test
    void tokenWithUnknownTypeStaysAnonymous() throws Exception {
        assertNull(run("Bearer " + forged("refresh", "7", TestFixtures.USER_AUDIENCE, null, null)));
        assertNull(filterWithFreshContext("Bearer " + forged(null, "7", TestFixtures.USER_AUDIENCE, null, null)));
    }

    @Test
    void nonNumericSubjectOnAnAccessTokenStaysAnonymous() throws Exception {
        assertNull(run("Bearer " + forged("access", "not-a-number", TestFixtures.USER_AUDIENCE, null, null)));
    }

    @Test
    void existingAuthenticationIsNotOverwritten() throws Exception {
        var existing = new UsernamePasswordAuthenticationToken("someone", null, List.of());
        SecurityContextHolder.getContext().setAuthentication(existing);

        Authentication auth = run("Bearer " + accessTokenForAdmin());

        assertSame(existing, auth);
    }

    private Authentication filterWithFreshContext(String authorization) throws Exception {
        SecurityContextHolder.clearContext();
        request = new MockHttpServletRequest("GET", "/api/auth/me");
        chainCalls.set(0);
        return run(authorization);
    }
}

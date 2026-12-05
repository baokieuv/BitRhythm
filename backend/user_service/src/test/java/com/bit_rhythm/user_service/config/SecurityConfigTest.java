package com.bit_rhythm.user_service.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the JWT -> authorities mapping that every @PreAuthorize / requestMatchers rule depends on.
 * (The URL rules themselves need a Spring context: see the integration-test suggestions.)
 */
class SecurityConfigTest {

    JwtAuthenticationConverter converter;

    @BeforeEach
    void setUp() {
        converter = ReflectionTestUtils.invokeMethod(new SecurityConfig(), "jwtAuthenticationConverter");
    }

    private Jwt.Builder jwt() {
        return Jwt.withTokenValue("t").header("alg", "none").subject("1")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
    }

    private Set<String> authorities(Jwt jwt) {
        return converter.convert(jwt).getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    @Test
    void tokenTypeAccess_becomesTOKEN_ACCESS() {
        assertThat(authorities(jwt().claim("token_type", "access").build())).contains("TOKEN_ACCESS");
    }

    @Test
    void tokenTypeService_becomesTOKEN_SERVICE() {
        assertThat(authorities(jwt().claim("token_type", "service").build())).contains("TOKEN_SERVICE");
    }

    @Test
    void tokenType_isUpperCased_whateverTheCase() {
        assertThat(authorities(jwt().claim("token_type", "AcCeSs").build())).contains("TOKEN_ACCESS");
    }

    @Test
    void noTokenType_noTokenAuthority_soUsersApiAndInternalApiAreBothDenied() {
        assertThat(authorities(jwt().build())).noneMatch(a -> a.startsWith("TOKEN_"));
    }

    @Test
    void refreshTokenType_isNotAnAccessToken() {
        Set<String> a = authorities(jwt().claim("token_type", "refresh").build());
        assertThat(a).contains("TOKEN_REFRESH").doesNotContain("TOKEN_ACCESS", "TOKEN_SERVICE");
    }

    @Test
    void roles_getTheRolePrefix_butAreNotPrefixedTwice() {
        Set<String> a = authorities(jwt().claim("roles", List.of("ADMIN", "ROLE_ARTIST")).build());
        assertThat(a).contains("ROLE_ADMIN", "ROLE_ARTIST").doesNotContain("ROLE_ROLE_ARTIST");
    }

    @Test
    void permissions_areKeptExactlyAsIssued_whichIsWhatPreAuthorizeChecks() {
        Set<String> a = authorities(jwt().claim("permissions", List.of("read:admin:users", "write:admin:users")).build());
        assertThat(a).contains("read:admin:users", "write:admin:users");
    }

    @Test
    void scopesListClaim_isKeptExactlyAsIssued_soHasAuthorityUsersReadWorksForServiceTokens() {
        Set<String> a = authorities(jwt().claim("scopes", List.of("users:read")).build());
        assertThat(a).contains("users:read");
    }

    /**
     * Characterisation: the standard "scope" claim (space separated string) is mapped by Spring with the SCOPE_ prefix.
     * InternalUserController uses hasAuthority('users:read'), which does NOT match SCOPE_users:read. A service token must
     * therefore carry the scope in "scopes" or "permissions". Worth checking against what auth-service really issues.
     */
    @Test
    void standardScopeClaim_getsTheSCOPE_prefix_andDoesNotSatisfyAPlainAuthority() {
        Set<String> a = authorities(jwt().claim("scope", "users:read profile").build());
        assertThat(a).contains("SCOPE_users:read", "SCOPE_profile").doesNotContain("users:read");
    }

    @Test
    void missingClaims_doNotCauseNullPointers() {
        assertThat(authorities(jwt().claim("x", "y").build())).isNotNull();
    }

    @Test
    void emptyLists_giveNoAuthorities() {
        Set<String> a = authorities(jwt().claim("roles", List.of()).claim("permissions", List.of()).claim("scopes", List.of()).build());
        assertThat(a).containsExactly("FACTOR_BEARER");
    }

    @Test
    void realisticUserToken() {
        Set<String> a = authorities(jwt().claim("token_type", "access").claim("roles", List.of("USER", "ARTIST")).build());
        assertThat(a).containsExactlyInAnyOrder("TOKEN_ACCESS", "ROLE_USER", "ROLE_ARTIST", "FACTOR_BEARER");
    }

    @Test
    void realisticAdminToken() {
        Set<String> a = authorities(jwt().claim("token_type", "access").claim("roles", List.of("ADMIN"))
                .claim("permissions", List.of("read:admin:users", "write:admin:users",
                        "read:admin:artist-verifications", "write:admin:artist-verifications")).build());
        assertThat(a).contains("TOKEN_ACCESS", "ROLE_ADMIN", "read:admin:users", "write:admin:users",
                "read:admin:artist-verifications", "write:admin:artist-verifications");
    }
}

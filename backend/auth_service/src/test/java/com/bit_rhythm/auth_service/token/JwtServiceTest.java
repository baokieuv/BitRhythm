package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.config.JwtProperties;
import com.bit_rhythm.auth_service.config.TokenSigningProperties;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.rbac.Role;
import com.bit_rhythm.auth_service.user.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {

    private static SigningKeyService keys;
    private static JwtService jwt;

    @BeforeAll
    static void setUp() {
        keys = new SigningKeyService(TestFixtures.signingProps());
        jwt = jwtService(keys, Duration.ofMinutes(15), TestFixtures.signingProps());
    }

    private static JwtService jwtService(SigningKeyService signingKeys, Duration accessTtl, TokenSigningProperties props) {
        return new JwtService(signingKeys, new JwtProperties(accessTtl, Duration.ofDays(14)), props);
    }

    private static User userWithRoles() {
        User user = TestFixtures.alice();
        Permission read = TestFixtures.permission(1L, "read:x", 0);
        Permission write = TestFixtures.permission(2L, "write:x", 0);
        user.getRoles().add(TestFixtures.role(1L, "ADMIN", 500, read, write));
        user.getRoles().add(TestFixtures.role(2L, "USER", 1, read));
        return user;
    }

    // --------------------------------------------------------------- access token

    @Test
    @SuppressWarnings("unchecked")
    void accessTokenCarriesIdentityRolesAndPermissions() {
        String token = jwt.generateAccessToken(userWithRoles());

        Claims claims = jwt.verify(token);

        assertEquals("42", claims.getSubject());
        assertEquals(TestFixtures.ISSUER, claims.getIssuer());
        assertTrue(claims.getAudience().contains(TestFixtures.USER_AUDIENCE));
        assertEquals("alice@example.com", claims.get(TokenClaims.EMAIL, String.class));
        assertEquals(TokenClaims.TYPE_ACCESS, claims.get(TokenClaims.TOKEN_TYPE, String.class));
        assertEquals(Set.of("ADMIN", "USER"), new HashSet<>(claims.get(TokenClaims.ROLES, List.class)));
        List<String> permissions = claims.get(TokenClaims.PERMISSIONS, List.class);
        assertEquals(2, permissions.size());                       // read:x is not duplicated
        assertEquals(Set.of("read:x", "write:x"), new HashSet<>(permissions));
        assertNotNull(claims.getId());
        assertNotNull(claims.getIssuedAt());
    }

    @Test
    void accessTokenExpiresAfterConfiguredTtl() {
        Claims claims = jwt.verify(jwt.generateAccessToken(userWithRoles()));
        long seconds = claims.getExpiration().toInstant().getEpochSecond() - claims.getIssuedAt().toInstant().getEpochSecond();
        assertEquals(900, seconds);
    }

    @Test
    void headerHasKeyIdAndRs256() {
        String token = jwt.generateAccessToken(userWithRoles());
        String header = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]), StandardCharsets.UTF_8);
        assertTrue(header.contains("\"kid\":\"auth-key-1\""), header);
        assertTrue(header.contains("\"alg\":\"RS256\""), header);
    }

    @Test
    void userWithoutRolesGetsEmptyRoleAndPermissionClaims() {
        Claims claims = jwt.verify(jwt.generateAccessToken(TestFixtures.alice()));
        assertEquals(List.of(), claims.get(TokenClaims.ROLES, List.class));
        assertEquals(List.of(), claims.get(TokenClaims.PERMISSIONS, List.class));
    }

    @Test
    void everyTokenHasAUniqueJti() {
        User user = userWithRoles();
        assertNotEquals(jwt.verify(jwt.generateAccessToken(user)).getId(),
                jwt.verify(jwt.generateAccessToken(user)).getId());
    }

    @Test
    void assertAccessTokenAcceptsAccessTokens() {
        Claims claims = jwt.verify(jwt.generateAccessToken(userWithRoles()));
        assertDoesNotThrow(() -> jwt.assertAccessToken(claims));
    }

    @Test
    void assertAccessTokenRejectsServiceTokens() {
        Claims claims = jwt.verify(jwt.generateServiceToken("svc", List.of("a"), List.of("bit-rhythm-api")).value());
        assertThrows(JwtException.class, () -> jwt.assertAccessToken(claims));
    }

    @Test
    void assertAccessTokenRejectsWrongAudience() {
        JwtService otherAudience = jwtService(keys, Duration.ofMinutes(15),
                TestFixtures.signingProps(TestFixtures.ISSUER, "other-api", "auth-service", "auth-key-1", null, null, List.of()));
        Claims claims = jwt.verify(otherAudience.generateAccessToken(userWithRoles()));
        assertThrows(JwtException.class, () -> jwt.assertAccessToken(claims));
    }

    // --------------------------------------------------------------- service token

    @Test
    void serviceTokenCarriesClientScopesAndAudiences() {
        JwtService.ServiceToken token = jwt.generateServiceToken(
                "orders", List.of("orders:read", "orders:write"), List.of("auth-service", "payments"));

        Claims claims = jwt.verify(token.value());

        assertEquals("orders", claims.getSubject());
        assertEquals("orders", claims.get(TokenClaims.CLIENT_ID, String.class));
        assertEquals("orders:read orders:write", claims.get(TokenClaims.SCOPE, String.class));
        assertEquals(TokenClaims.TYPE_SERVICE, claims.get(TokenClaims.TOKEN_TYPE, String.class));
        assertTrue(claims.getAudience().containsAll(List.of("auth-service", "payments")));
        assertEquals(300, token.expiresInSeconds());
        assertNotNull(token.issuedAt());
        assertTrue(token.expiresAt().isAfter(token.issuedAt()));
    }

    @Test
    void assertServiceTokenRequiresSelfAudience() {
        Claims ok = jwt.verify(jwt.generateServiceToken("svc", List.of(), List.of("auth-service")).value());
        Claims other = jwt.verify(jwt.generateServiceToken("svc", List.of(), List.of("orders")).value());

        assertDoesNotThrow(() -> jwt.assertServiceToken(ok));
        assertThrows(JwtException.class, () -> jwt.assertServiceToken(other));
    }

    @Test
    void assertServiceTokenRejectsAccessTokens() {
        Claims claims = jwt.verify(jwt.generateAccessToken(userWithRoles()));
        assertThrows(JwtException.class, () -> jwt.assertServiceToken(claims));
    }

    @Test
    void serviceTokenExpiresInSecondsIsAtLeastOne() {
        var token = new JwtService.ServiceToken("t", Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:00Z"));
        assertEquals(1, token.expiresInSeconds());
    }

    // --------------------------------------------------------------- verification failures

    @Test
    void expiredTokenIsRejected() {
        String token = jwtService(keys, Duration.ofMinutes(-5), TestFixtures.signingProps())
                .generateAccessToken(userWithRoles());
        assertThrows(JwtException.class, () -> jwt.verify(token));
    }

    @Test
    void tokenExpiredWithinClockSkewIsStillAccepted() {
        String token = jwtService(keys, Duration.ofSeconds(-10), TestFixtures.signingProps())
                .generateAccessToken(userWithRoles());
        assertDoesNotThrow(() -> jwt.verify(token));
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() {
        JwtService evil = jwtService(keys, Duration.ofMinutes(15),
                TestFixtures.signingProps("http://evil", "bit-rhythm-api", "auth-service", "auth-key-1", null, null, List.of()));
        String token = evil.generateAccessToken(userWithRoles());
        assertThrows(JwtException.class, () -> jwt.verify(token));
    }

    @Test
    void tokenSignedWithAnotherKeyUnderTheSameKeyIdIsRejected() {
        SigningKeyService attackerKeys = new SigningKeyService(TestFixtures.signingProps());
        String forged = jwtService(attackerKeys, Duration.ofMinutes(15), TestFixtures.signingProps())
                .generateAccessToken(userWithRoles());
        assertThrows(JwtException.class, () -> jwt.verify(forged));
    }

    @Test
    void tokenWithUnknownKeyIdIsRejected() {
        TokenSigningProperties otherKid = TestFixtures.signingProps(
                TestFixtures.ISSUER, "bit-rhythm-api", "auth-service", "some-other-kid", null, null, List.of());
        String token = jwtService(new SigningKeyService(otherKid), Duration.ofMinutes(15), otherKid)
                .generateAccessToken(userWithRoles());
        assertThrows(JwtException.class, () -> jwt.verify(token));
    }

    @Test
    void tamperedPayloadIsRejected() {
        String token = jwt.generateAccessToken(userWithRoles());
        String[] parts = token.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"sub\":\"42\"", "\"sub\":\"1\"");
        String tampered = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
        assertThrows(JwtException.class, () -> jwt.verify(tampered));
    }

    @Test
    void unsignedTokenIsRejected() {
        String unsigned = Jwts.builder().issuer(TestFixtures.ISSUER).subject("1")
                .expiration(Date.from(Instant.now().plusSeconds(60))).compact();
        assertThrows(JwtException.class, () -> jwt.verify(unsigned));
    }

    @Test
    void garbageIsRejected() {
        assertThrows(JwtException.class, () -> jwt.verify("not.a.jwt"));
        assertThrows(JwtException.class, () -> jwt.verify("abc"));
    }

    @Test
    void blankOrNullTokenIsRejectedWithIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> jwt.verify(""));
        assertThrows(IllegalArgumentException.class, () -> jwt.verify(null));
    }

    @Test
    void tokenSignedWithRetiredKeyStillVerifies() {
        var oldPair = TestFixtures.rsaKeyPair();
        var retired = new TokenSigningProperties.RetiredKey("auth-key-0", TestFixtures.publicPem(oldPair));
        SigningKeyService rotated = new SigningKeyService(TestFixtures.signingProps(
                TestFixtures.ISSUER, "bit-rhythm-api", "auth-service", "auth-key-2", null, null, List.of(retired)));
        JwtService rotatedJwt = jwtService(rotated, Duration.ofMinutes(15), TestFixtures.signingProps());

        String oldToken = Jwts.builder().header().keyId("auth-key-0").and()
                .issuer(TestFixtures.ISSUER).subject("42")
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(oldPair.getPrivate(), Jwts.SIG.RS256).compact();

        assertEquals("42", rotatedJwt.verify(oldToken).getSubject());
    }

    @Test
    void tokenWithoutAudienceFailsTheAudienceAssertion() {
        String token = Jwts.builder().header().keyId(keys.getActiveKeyId()).and()
                .issuer(TestFixtures.ISSUER).subject("42")
                .claim(TokenClaims.TOKEN_TYPE, TokenClaims.TYPE_ACCESS)
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .signWith(keys.getSigningKey(), Jwts.SIG.RS256).compact();
        Claims claims = jwt.verify(token);
        assertThrows(JwtException.class, () -> jwt.assertAccessToken(claims));
    }
}

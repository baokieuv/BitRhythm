package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.config.JwtProperties;
import com.bit_rhythm.auth_service.token.dto.response.TokenIntrospectionResponse;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TokenIntrospectionServiceTest {

    private static SigningKeyService keys;
    private static JwtService jwt;

    @Mock private ServiceClientRepository clientRepository;
    private TokenIntrospectionService service;

    @BeforeAll
    static void keys() {
        keys = new SigningKeyService(TestFixtures.signingProps());
        jwt = new JwtService(keys, new JwtProperties(Duration.ofMinutes(15), Duration.ofDays(14)), TestFixtures.signingProps());
    }

    @BeforeEach
    void setUp() {
        service = new TokenIntrospectionService(jwt, clientRepository);
    }

    private void clientIsActive(String clientId, boolean active) {
        when(clientRepository.findByClientIdAndIsActiveTrueAndIsDeleted(eq(clientId), eq(TestFixtures.NOT_DELETED)))
                .thenReturn(active ? Optional.of(TestFixtures.serviceClient(clientId, "auth-service")) : Optional.empty());
    }

    private String forged(String type, String clientId, Instant expiresAt) {
        var builder = Jwts.builder().header().keyId(keys.getActiveKeyId()).and()
                .issuer(TestFixtures.ISSUER).subject("sub-1")
                .audience().add("auth-service").and()
                .id("jti-1")
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(expiresAt));
        if (type != null) builder.claim(TokenClaims.TOKEN_TYPE, type);
        if (clientId != null) builder.claim(TokenClaims.CLIENT_ID, clientId);
        return builder.signWith(keys.getSigningKey(), Jwts.SIG.RS256).compact();
    }

    @Test
    void validUserAccessTokenIsActive() {
        var user = TestFixtures.alice();
        String token = jwt.generateAccessToken(user);

        TokenIntrospectionResponse response = service.introspect(token);

        assertTrue(response.active());
        assertEquals("access", response.tokenType());
        assertEquals("42", response.sub());
        assertEquals(TestFixtures.ISSUER, response.iss());
        assertEquals(List.of(TestFixtures.USER_AUDIENCE), response.aud());
        assertNotNull(response.jti());
        assertTrue(response.exp() > response.iat());
        assertNull(response.clientId());
        verifyNoInteractions(clientRepository);
    }

    @Test
    void validServiceTokenOfActiveClientIsActive() {
        clientIsActive("orders", true);
        String token = jwt.generateServiceToken("orders", List.of("orders:read", "orders:write"), List.of("auth-service")).value();

        TokenIntrospectionResponse response = service.introspect(token);

        assertTrue(response.active());
        assertEquals("service", response.tokenType());
        assertEquals("orders", response.clientId());
        assertEquals("orders:read orders:write", response.scope());
        assertEquals("orders", response.sub());
        assertEquals(List.of("auth-service"), response.aud());
    }

    @Test
    void serviceTokenOfDisabledOrDeletedClientIsInactive() {
        clientIsActive("orders", false);
        String token = jwt.generateServiceToken("orders", List.of(), List.of("auth-service")).value();

        assertFalse(service.introspect(token).active());
    }

    @Test
    void serviceTokenWithoutClientIdClaimIsInactive() {
        assertFalse(service.introspect(forged("service", null, Instant.now().plusSeconds(60))).active());
    }

    @Test
    void tokenWithUnknownOrMissingTypeIsInactive() {
        assertFalse(service.introspect(forged("refresh", null, Instant.now().plusSeconds(60))).active());
        assertFalse(service.introspect(forged(null, null, Instant.now().plusSeconds(60))).active());
    }

    @Test
    void expiredTokenIsInactive() {
        assertFalse(service.introspect(forged("access", null, Instant.now().minusSeconds(3600))).active());
    }

    @Test
    void garbageAndTamperedTokensAreInactive() {
        assertFalse(service.introspect("garbage").active());
        String token = jwt.generateAccessToken(TestFixtures.alice());
        assertFalse(service.introspect(token.substring(0, token.length() - 4) + "AAAA").active());
    }

    @Test
    void tokenSignedByAnotherKeyIsInactive() {
        SigningKeyService attacker = new SigningKeyService(TestFixtures.signingProps());
        JwtService attackerJwt = new JwtService(attacker, new JwtProperties(Duration.ofMinutes(15), Duration.ofDays(14)),
                TestFixtures.signingProps());
        assertFalse(service.introspect(attackerJwt.generateAccessToken(TestFixtures.alice())).active());
    }

    @Test
    void surroundingWhitespaceIsTrimmed() {
        String token = jwt.generateAccessToken(TestFixtures.alice());
        assertTrue(service.introspect("  " + token + "\n").active());
    }

    @Test
    void inactiveResponseExposesNothingElse() {
        TokenIntrospectionResponse inactive = TokenIntrospectionResponse.inactive();
        assertFalse(inactive.active());
        assertNull(inactive.sub());
        assertNull(inactive.scope());
        assertNull(inactive.clientId());
        assertNull(inactive.aud());
        assertNull(inactive.exp());
    }
}

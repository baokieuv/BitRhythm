package com.bit_rhythm.auth_service.token;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.enums.RevokeReason;
import com.bit_rhythm.auth_service.common.exception.AuthCode;
import com.bit_rhythm.auth_service.common.exception.AuthException;
import com.bit_rhythm.auth_service.common.util.CryptoService;
import com.bit_rhythm.auth_service.config.JwtProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {

    @Mock private RefreshTokenRepository repository;

    private final CryptoService crypto = new CryptoService();
    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        service = new RefreshTokenService(repository, crypto, new JwtProperties(Duration.ofMinutes(15), Duration.ofDays(14)));
    }

    private RefreshToken stored(String raw, LocalDateTime expiresAt, LocalDateTime revokedAt) {
        return RefreshToken.builder().id(1L).userId(42L).familyId(7L)
                .tokenHash(crypto.hashToken(raw))
                .issuedAt(LocalDateTime.now().minusDays(1))
                .expiresAt(expiresAt).revokedAt(revokedAt).build();
    }

    // ------------------------------------------------------------------ issue

    @Test
    void issueStoresOnlyTheHashAndReturnsTheRawToken() {
        RefreshTokenService.IssuedToken issued = service.issue(TestFixtures.alice(), "1.2.3.4", "agent");

        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository).save(saved.capture());
        RefreshToken entity = saved.getValue();

        assertEquals(86, issued.rawToken().length());
        assertEquals(crypto.hashToken(issued.rawToken()), entity.getTokenHash());
        assertNotEquals(issued.rawToken(), entity.getTokenHash());
        assertEquals(42L, entity.getUserId());
        assertTrue(entity.getFamilyId() > 0);
        assertEquals("1.2.3.4", entity.getIpAddress());
        assertEquals("agent", entity.getUserAgent());
        assertNull(entity.getRevokedAt());
        assertEquals(42L, issued.reference().userId());
        assertEquals(entity.getFamilyId(), issued.reference().familyId());
    }

    @Test
    void issueSetsExpiryFromConfiguredTtl() {
        LocalDateTime before = LocalDateTime.now();
        service.issue(TestFixtures.alice(), "ip", "agent");

        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository).save(saved.capture());
        LocalDateTime expiresAt = saved.getValue().getExpiresAt();

        assertFalse(expiresAt.isBefore(before.plusDays(14)));
        assertFalse(expiresAt.isAfter(LocalDateTime.now().plusDays(14)));
    }

    @Test
    void issueTruncatesVeryLongUserAgentTo512() {
        service.issue(TestFixtures.alice(), "ip", "x".repeat(2_000));

        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository).save(saved.capture());
        assertEquals(512, saved.getValue().getUserAgent().length());
    }

    @Test
    void issueAcceptsNullUserAgentAndExactly512Chars() {
        service.issue(TestFixtures.alice(), "ip", null);
        service.issue(TestFixtures.alice(), "ip", "y".repeat(512));

        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository, times(2)).save(saved.capture());
        assertNull(saved.getAllValues().get(0).getUserAgent());
        assertEquals(512, saved.getAllValues().get(1).getUserAgent().length());
    }

    @Test
    void eachLoginStartsANewFamilyAndNewToken() {
        var a = service.issue(TestFixtures.alice(), "ip", "ua");
        var b = service.issue(TestFixtures.alice(), "ip", "ua");
        assertNotEquals(a.rawToken(), b.rawToken());
        assertNotEquals(a.reference().familyId(), b.reference().familyId());
    }

    // ------------------------------------------------------------------ rotate

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void rotateRejectsBlankTokenWithoutHittingTheDatabase(String raw) {
        AuthException ex = assertThrows(AuthException.class, () -> service.rotate(raw, "ip", "ua"));
        assertEquals(AuthCode.INVALID_REFRESH_TOKEN, ex.getErrorCode());
        verifyNoInteractions(repository);
    }

    @Test
    void rotateRejectsUnknownToken() {
        when(repository.findByTokenHashForUpdate(anyString())).thenReturn(Optional.empty());

        AuthException ex = assertThrows(AuthException.class, () -> service.rotate("unknown", "ip", "ua"));

        assertEquals(AuthCode.INVALID_REFRESH_TOKEN, ex.getErrorCode());
        verify(repository, never()).save(any());
    }

    @Test
    void rotateRevokesOldTokenAndIssuesNewOneInTheSameFamily() {
        RefreshToken current = stored("old-raw", LocalDateTime.now().plusDays(1), null);
        when(repository.findByTokenHashForUpdate(crypto.hashToken("old-raw"))).thenReturn(Optional.of(current));

        RefreshTokenService.IssuedToken rotated = service.rotate("old-raw", "9.9.9.9", "new-agent");

        assertNotNull(current.getRevokedAt());
        assertEquals(RevokeReason.ROTATED.name(), current.getRevokedReason());
        assertNotEquals("old-raw", rotated.rawToken());
        assertEquals(42L, rotated.reference().userId());
        assertEquals(7L, rotated.reference().familyId());

        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository, times(2)).save(saved.capture());
        RefreshToken fresh = saved.getAllValues().get(1);
        assertEquals(7L, fresh.getFamilyId());
        assertEquals("9.9.9.9", fresh.getIpAddress());
        assertEquals("new-agent", fresh.getUserAgent());
        assertEquals(crypto.hashToken(rotated.rawToken()), fresh.getTokenHash());
    }

    @Test
    void reusingAnAlreadyRotatedTokenRevokesTheWholeFamily() {
        RefreshToken reused = stored("stolen", LocalDateTime.now().plusDays(1), LocalDateTime.now().minusMinutes(1));
        when(repository.findByTokenHashForUpdate(crypto.hashToken("stolen"))).thenReturn(Optional.of(reused));

        AuthException ex = assertThrows(AuthException.class, () -> service.rotate("stolen", "ip", "ua"));

        assertEquals(AuthCode.INVALID_REFRESH_TOKEN, ex.getErrorCode());
        verify(repository).revokeFamily(eq(7L), eq(RevokeReason.TOKEN_REUSE.name()), any(LocalDateTime.class));
        verify(repository, never()).save(any());
    }

    @Test
    void expiredTokenIsMarkedExpiredAndRejected() {
        RefreshToken expired = stored("exp", LocalDateTime.now().minusSeconds(1), null);
        when(repository.findByTokenHashForUpdate(crypto.hashToken("exp"))).thenReturn(Optional.of(expired));

        AuthException ex = assertThrows(AuthException.class, () -> service.rotate("exp", "ip", "ua"));

        assertEquals(AuthCode.INVALID_REFRESH_TOKEN, ex.getErrorCode());
        assertEquals(RevokeReason.EXPIRED.name(), expired.getRevokedReason());
        assertNotNull(expired.getRevokedAt());
        verify(repository, times(1)).save(expired);
        verify(repository, never()).revokeFamily(anyLong(), anyString(), any());
    }

    @Test
    void tokenExpiringExactlyNowIsTreatedAsExpired() {
        RefreshToken edge = stored("edge", LocalDateTime.now(), null);
        when(repository.findByTokenHashForUpdate(crypto.hashToken("edge"))).thenReturn(Optional.of(edge));

        assertThrows(AuthException.class, () -> service.rotate("edge", "ip", "ua"));
    }

    // ------------------------------------------------------------------ revoke

    @Test
    void revokeMarksActiveTokenWithReason() {
        RefreshToken active = stored("raw", LocalDateTime.now().plusDays(1), null);
        when(repository.findByTokenHash(crypto.hashToken("raw"))).thenReturn(Optional.of(active));

        service.revoke("raw", RevokeReason.LOGOUT);

        assertNotNull(active.getRevokedAt());
        assertEquals("LOGOUT", active.getRevokedReason());
        verify(repository).save(active);
    }

    @Test
    void revokeIsNoOpForBlankUnknownOrAlreadyRevokedTokens() {
        service.revoke(null, RevokeReason.LOGOUT);
        service.revoke("  ", RevokeReason.LOGOUT);
        verifyNoInteractions(repository);

        when(repository.findByTokenHash(anyString())).thenReturn(Optional.empty());
        assertDoesNotThrow(() -> service.revoke("unknown", RevokeReason.LOGOUT));

        LocalDateTime revokedAt = LocalDateTime.now().minusHours(1);
        RefreshToken already = stored("done", LocalDateTime.now().plusDays(1), revokedAt);
        already.setRevokedReason("ROTATED");
        when(repository.findByTokenHash(crypto.hashToken("done"))).thenReturn(Optional.of(already));
        service.revoke("done", RevokeReason.LOGOUT);

        assertEquals(revokedAt, already.getRevokedAt());
        assertEquals("ROTATED", already.getRevokedReason());
        verify(repository, never()).save(any());
    }

    @Test
    void revokeAllDelegatesWithReasonName() {
        service.revokeAll(42L, RevokeReason.PASSWORD_CHANGED);
        verify(repository).revokeAllByUser(eq(42L), eq("PASSWORD_CHANGED"), any(LocalDateTime.class));
    }

    // ------------------------------------------------------------------ purge

    @Test
    void purgeDeletesTokensExpiredBeforeNowMinusRetention() {
        when(repository.deleteExpiredBefore(any())).thenReturn(3);
        LocalDateTime before = LocalDateTime.now().minusDays(7);

        int deleted = service.purgeExpired(Duration.ofDays(7));

        ArgumentCaptor<LocalDateTime> threshold = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repository).deleteExpiredBefore(threshold.capture());
        assertEquals(3, deleted);
        assertFalse(threshold.getValue().isBefore(before));
        assertFalse(threshold.getValue().isAfter(LocalDateTime.now().minusDays(7)));
    }
}

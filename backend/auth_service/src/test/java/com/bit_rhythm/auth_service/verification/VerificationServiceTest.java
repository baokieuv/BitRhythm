package com.bit_rhythm.auth_service.verification;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.enums.Purpose;
import com.bit_rhythm.auth_service.common.enums.RevokeReason;
import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.common.exception.AuthCode;
import com.bit_rhythm.auth_service.common.exception.AuthException;
import com.bit_rhythm.auth_service.common.util.CryptoService;
import com.bit_rhythm.auth_service.config.AppProperties;
import com.bit_rhythm.auth_service.event.UserEventPublisher;
import com.bit_rhythm.auth_service.token.RefreshTokenService;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.auth_service.user.UserRepository;
import com.bit_rhythm.auth_service.user.UserService;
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
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class VerificationServiceTest {

    @Mock private OneTimeTokenRepository tokenRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserEventPublisher publisher;
    @Mock private UserService userService;
    @Mock private RefreshTokenService refreshTokenService;

    private final CryptoService crypto = new CryptoService();
    private VerificationService service;
    private User user;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(Duration.ofHours(24), "http://v", "http://r",
                new AppProperties.Topics("n", "a"), new AppProperties.Admin("e", "u", "p"),
                new AppProperties.RateLimit(false, List.of()));
        service = new VerificationService(tokenRepository, userRepository, crypto, props, publisher, userService, refreshTokenService);
        user = TestFixtures.alice();
        user.setEmailVerified(false);
        user.setStatus(UserStatus.PENDING_VERIFICATION.name());
    }

    private OneTimeToken token(String raw, Purpose purpose, LocalDateTime expiresAt, LocalDateTime usedAt) {
        return OneTimeToken.builder().id(5L).userId(42L).type(purpose.name())
                .tokenHash(crypto.hashToken(raw)).expiresAt(expiresAt).usedAt(usedAt).build();
    }

    // ------------------------------------------------------------ issueToken

    @Test
    void issueTokenStoresOnlyTheHashAndSendsTheRawToken() {
        LocalDateTime before = LocalDateTime.now();

        service.issueToken(user, Purpose.EMAIL_VERIFICATION);

        ArgumentCaptor<String> raw = ArgumentCaptor.forClass(String.class);
        verify(publisher).publishVerificationNotification(eq(user), raw.capture(), eq(Purpose.EMAIL_VERIFICATION));
        ArgumentCaptor<OneTimeToken> saved = ArgumentCaptor.forClass(OneTimeToken.class);
        verify(tokenRepository).save(saved.capture());

        assertEquals(crypto.hashToken(raw.getValue()), saved.getValue().getTokenHash());
        assertNotEquals(raw.getValue(), saved.getValue().getTokenHash());
        assertEquals(42L, saved.getValue().getUserId());
        assertEquals("EMAIL_VERIFICATION", saved.getValue().getType());
        assertNull(saved.getValue().getUsedAt());
        assertFalse(saved.getValue().getExpiresAt().isBefore(before.plusHours(24)));
        assertFalse(saved.getValue().getExpiresAt().isAfter(LocalDateTime.now().plusHours(24)));
    }

    @Test
    void issueTokenInvalidatesPreviouslyActiveTokensOfTheSamePurposeFirst() {
        service.issueToken(user, Purpose.PASSWORD_RESET);

        var order = inOrder(tokenRepository);
        order.verify(tokenRepository).invalidateActiveTokens(eq(42L), eq("PASSWORD_RESET"), any(LocalDateTime.class));
        order.verify(tokenRepository).save(any(OneTimeToken.class));
    }

    @Test
    void issueTokenRejectsMissingArguments() {
        User noId = TestFixtures.alice();
        noId.setId(null);

        assertThrows(IllegalArgumentException.class, () -> service.issueToken(null, Purpose.EMAIL_VERIFICATION));
        assertThrows(IllegalArgumentException.class, () -> service.issueToken(noId, Purpose.EMAIL_VERIFICATION));
        assertThrows(IllegalArgumentException.class, () -> service.issueToken(user, null));
        verifyNoInteractions(tokenRepository, publisher);
    }

    @Test
    void everyIssuedTokenIsDifferent() {
        service.issueToken(user, Purpose.EMAIL_VERIFICATION);
        service.issueToken(user, Purpose.EMAIL_VERIFICATION);

        ArgumentCaptor<String> raw = ArgumentCaptor.forClass(String.class);
        verify(publisher, times(2)).publishVerificationNotification(any(), raw.capture(), any());
        assertNotEquals(raw.getAllValues().get(0), raw.getAllValues().get(1));
    }

    // ------------------------------------------------------------ verifyEmail

    @Test
    void verifyEmailActivatesThePendingAccount() {
        when(tokenRepository.findByTokenHashAndType(crypto.hashToken("good"), "EMAIL_VERIFICATION"))
                .thenReturn(Optional.of(token("good", Purpose.EMAIL_VERIFICATION, LocalDateTime.now().plusHours(1), null)));
        when(tokenRepository.markAsUsed(eq(5L), any(LocalDateTime.class))).thenReturn(1);
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));

        service.verifyEmail("good");

        assertTrue(user.getEmailVerified());
        assertEquals(UserStatus.ACTIVE.name(), user.getStatus());
        verify(userRepository).save(user);
    }

    @Test
    void verifyEmailMarksTheEmailVerifiedButKeepsADisabledAccountDisabled() {
        user.setStatus(UserStatus.DISABLED.name());
        when(tokenRepository.findByTokenHashAndType(anyString(), eq("EMAIL_VERIFICATION")))
                .thenReturn(Optional.of(token("good", Purpose.EMAIL_VERIFICATION, LocalDateTime.now().plusHours(1), null)));
        when(tokenRepository.markAsUsed(anyLong(), any())).thenReturn(1);
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));

        service.verifyEmail("good");

        assertTrue(user.getEmailVerified());
        assertEquals(UserStatus.DISABLED.name(), user.getStatus());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void verifyEmailRejectsBlankToken(String raw) {
        assertInvalid(() -> service.verifyEmail(raw));
        verifyNoInteractions(tokenRepository, userRepository);
    }

    @Test
    void verifyEmailRejectsUnknownToken() {
        when(tokenRepository.findByTokenHashAndType(anyString(), anyString())).thenReturn(Optional.empty());

        assertInvalid(() -> service.verifyEmail("unknown"));
        verify(tokenRepository, never()).markAsUsed(anyLong(), any());
    }

    @Test
    void verifyEmailRejectsAlreadyUsedToken() {
        when(tokenRepository.findByTokenHashAndType(anyString(), anyString())).thenReturn(Optional.of(
                token("used", Purpose.EMAIL_VERIFICATION, LocalDateTime.now().plusHours(1), LocalDateTime.now().minusMinutes(1))));

        assertInvalid(() -> service.verifyEmail("used"));
        verify(tokenRepository, never()).markAsUsed(anyLong(), any());
        verifyNoInteractions(userRepository);
    }

    @Test
    void verifyEmailRejectsExpiredToken() {
        when(tokenRepository.findByTokenHashAndType(anyString(), anyString())).thenReturn(Optional.of(
                token("old", Purpose.EMAIL_VERIFICATION, LocalDateTime.now().minusSeconds(1), null)));

        assertInvalid(() -> service.verifyEmail("old"));
        verify(tokenRepository, never()).markAsUsed(anyLong(), any());
    }

    @Test
    void verifyEmailLosingTheRaceToAConcurrentRequestIsRejected() {
        when(tokenRepository.findByTokenHashAndType(anyString(), anyString())).thenReturn(Optional.of(
                token("race", Purpose.EMAIL_VERIFICATION, LocalDateTime.now().plusHours(1), null)));
        when(tokenRepository.markAsUsed(eq(5L), any())).thenReturn(0);

        AuthException ex = assertThrows(AuthException.class, () -> service.verifyEmail("race"));

        assertEquals(AuthCode.INVALID_CREDENTIALS, ex.getErrorCode());
        verifyNoInteractions(userRepository);
    }

    @Test
    void verifyEmailForAMissingUserIsRejected() {
        when(tokenRepository.findByTokenHashAndType(anyString(), anyString())).thenReturn(Optional.of(
                token("good", Purpose.EMAIL_VERIFICATION, LocalDateTime.now().plusHours(1), null)));
        when(tokenRepository.markAsUsed(anyLong(), any())).thenReturn(1);
        when(userRepository.findById(42L)).thenReturn(Optional.empty());

        assertInvalid(() -> service.verifyEmail("good"));
    }

    // ------------------------------------------------------------ resend

    @Test
    void resendRevokesSessionsAndIssuesANewVerificationToken() {
        when(userService.findOptionalByEmail("alice@example.com")).thenReturn(Optional.of(user));

        service.resendVerificationEmail("alice@example.com");

        verify(refreshTokenService).revokeAll(42L, RevokeReason.ROTATED);
        verify(tokenRepository).invalidateActiveTokens(eq(42L), eq("EMAIL_VERIFICATION"), any());
        verify(tokenRepository).save(any(OneTimeToken.class));
        verify(publisher).publishVerificationNotification(eq(user), anyString(), eq(Purpose.EMAIL_VERIFICATION));
    }

    @Test
    void resendIsSilentForUnknownEmail() {
        when(userService.findOptionalByEmail("ghost@example.com")).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> service.resendVerificationEmail("ghost@example.com"));
        verifyNoInteractions(tokenRepository, publisher, refreshTokenService);
    }

    @Test
    void resendIsSilentForAlreadyVerifiedUser() {
        user.setEmailVerified(true);
        when(userService.findOptionalByEmail("alice@example.com")).thenReturn(Optional.of(user));

        service.resendVerificationEmail("alice@example.com");

        verifyNoInteractions(tokenRepository, publisher, refreshTokenService);
    }

    @Test
    void resendIsSilentForDisabledUser() {
        user.setStatus(UserStatus.DISABLED.name());
        when(userService.findOptionalByEmail("alice@example.com")).thenReturn(Optional.of(user));

        service.resendVerificationEmail("alice@example.com");

        verifyNoInteractions(tokenRepository, publisher, refreshTokenService);
    }

    // ------------------------------------------------------------ password reset token

    @Test
    void consumePasswordResetReturnsTheOwner() {
        when(tokenRepository.findByTokenHashAndType(crypto.hashToken("reset"), "PASSWORD_RESET"))
                .thenReturn(Optional.of(token("reset", Purpose.PASSWORD_RESET, LocalDateTime.now().plusMinutes(10), null)));
        when(tokenRepository.markAsUsed(eq(5L), any())).thenReturn(1);
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));

        assertSame(user, service.consumePasswordReset("reset"));
    }

    @Test
    void aTokenOfAnotherPurposeCannotBeUsedForPasswordReset() {
        // an EMAIL_VERIFICATION token is simply not found under the PASSWORD_RESET type
        when(tokenRepository.findByTokenHashAndType(anyString(), eq("PASSWORD_RESET"))).thenReturn(Optional.empty());

        assertInvalid(() -> service.consumePasswordReset("email-verification-token"));
    }

    @Test
    void consumePasswordResetRejectsUsedExpiredAndBlankTokens() {
        when(tokenRepository.findByTokenHashAndType(eq(crypto.hashToken("used")), anyString())).thenReturn(Optional.of(
                token("used", Purpose.PASSWORD_RESET, LocalDateTime.now().plusMinutes(10), LocalDateTime.now())));
        when(tokenRepository.findByTokenHashAndType(eq(crypto.hashToken("expired")), anyString())).thenReturn(Optional.of(
                token("expired", Purpose.PASSWORD_RESET, LocalDateTime.now().minusMinutes(10), null)));

        assertInvalid(() -> service.consumePasswordReset("used"));
        assertInvalid(() -> service.consumePasswordReset("expired"));
        assertInvalid(() -> service.consumePasswordReset(" "));
        assertInvalid(() -> service.consumePasswordReset(null));
    }

    private void assertInvalid(org.junit.jupiter.api.function.Executable action) {
        AuthException ex = assertThrows(AuthException.class, action);
        assertEquals(AuthCode.INVALID_REFRESH_TOKEN, ex.getErrorCode());
    }
}

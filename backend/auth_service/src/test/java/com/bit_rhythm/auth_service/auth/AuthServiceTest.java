package com.bit_rhythm.auth_service.auth;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.auth.dto.request.ChangePasswordRequest;
import com.bit_rhythm.auth_service.auth.dto.request.LoginRequest;
import com.bit_rhythm.auth_service.auth.dto.request.RefreshTokenRequest;
import com.bit_rhythm.auth_service.auth.dto.request.RegisterRequest;
import com.bit_rhythm.auth_service.auth.dto.request.ResetPasswordRequest;
import com.bit_rhythm.auth_service.auth.dto.response.TokenResponse;
import com.bit_rhythm.auth_service.auth.dto.response.UserResponse;
import com.bit_rhythm.auth_service.common.enums.Purpose;
import com.bit_rhythm.auth_service.common.enums.RevokeReason;
import com.bit_rhythm.auth_service.common.enums.UserEventType;
import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.common.exception.AuthCode;
import com.bit_rhythm.auth_service.common.exception.AuthException;
import com.bit_rhythm.auth_service.config.JwtProperties;
import com.bit_rhythm.auth_service.event.UserEventPublisher;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.rbac.Role;
import com.bit_rhythm.auth_service.token.JwtService;
import com.bit_rhythm.auth_service.token.RefreshToken;
import com.bit_rhythm.auth_service.token.RefreshTokenService;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.auth_service.user.UserService;
import com.bit_rhythm.auth_service.verification.VerificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserService userService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private LoginAttemptService loginAttemptService;
    @Mock private JwtService jwtService;
    @Mock private RefreshTokenService refreshTokenService;
    @Mock private JwtProperties jwtProperties;
    @Mock private VerificationService verificationService;
    @Mock private UserEventPublisher eventPublisher;

    @InjectMocks private AuthService authService;

    private User user;
    private static final LoginRequest LOGIN = new LoginRequest("alice@example.com", "correct-password");
    private static final RefreshTokenRequest REFRESH = new RefreshTokenRequest("refresh-token");

    @BeforeEach
    void setUp() {
        user = TestFixtures.alice();
        when(passwordEncoder.encode(anyString())).thenReturn("dummy-hash");
        authService.initDummyPasswordHash();
    }

    // ------------------------------------------------------------ register

    @Test
    void registerIssuesVerificationAndPublishesRegistrationEvent() {
        RegisterRequest request = new RegisterRequest("alice", "alice@example.com", "a-very-secure-password");
        when(userService.register(request)).thenReturn(user);

        UserResponse response = authService.register(request);

        assertEquals(42L, response.id());
        assertEquals("alice@example.com", response.email());
        verify(verificationService).issueToken(user, Purpose.EMAIL_VERIFICATION);
        verify(eventPublisher).publishUserEvent(user, UserEventType.USER_REGISTERED);
    }

    @Test
    void registerDuplicateUserPropagatesAndSendsNothing() {
        RegisterRequest request = new RegisterRequest("alice", "alice@example.com", "a-very-secure-password");
        when(userService.register(request)).thenThrow(new AuthException(AuthCode.USER_ALREADY_EXISTS));

        assertAuthCode(AuthCode.USER_ALREADY_EXISTS, () -> authService.register(request));

        verifyNoInteractions(verificationService, eventPublisher);
    }

    // ------------------------------------------------------------ login

    @Test
    void loginWithValidCredentialsRecordsSuccessAndReturnsTokens() {
        stubSuccessfulLogin("alice@example.com");
        when(refreshTokenService.issue(user, "127.0.0.1", "test-agent")).thenReturn(issuedToken("refresh-token"));

        TokenResponse response = authService.login(LOGIN, "127.0.0.1", "test-agent");

        assertEquals(new TokenResponse("access-token", "refresh-token", "Bearer", 600), response);
        verify(loginAttemptService).recordSuccess(user);
        verify(refreshTokenService).issue(user, "127.0.0.1", "test-agent");
    }

    @Test
    void loginByUsernameWorksToo() {
        LoginRequest byUsername = new LoginRequest("alice", "correct-password");
        stubSuccessfulLogin("alice");
        when(refreshTokenService.issue(user, "ip", "agent")).thenReturn(issuedToken("r"));

        assertEquals("access-token", authService.login(byUsername, "ip", "agent").accessToken());
    }

    @Test
    void loginChecksLockBeforeRecordingSuccess() {
        stubSuccessfulLogin("alice@example.com");
        when(refreshTokenService.issue(any(), any(), any())).thenReturn(issuedToken("r"));

        authService.login(LOGIN, "ip", "agent");

        InOrder order = inOrder(loginAttemptService, refreshTokenService);
        order.verify(loginAttemptService).isLocked(user);
        order.verify(loginAttemptService).recordSuccess(user);
        order.verify(refreshTokenService).issue(user, "ip", "agent");
    }

    @Test
    void loginWithUnknownUserUsesDummyHashAndDoesNotIssueTokens() {
        when(userService.findOptionalByIdentifier("missing@example.com")).thenReturn(Optional.empty());
        LoginRequest request = new LoginRequest("missing@example.com", "wrong-password");
        when(passwordEncoder.matches("wrong-password", "dummy-hash")).thenReturn(false);

        assertAuthCode(AuthCode.INVALID_CREDENTIALS, () -> authService.login(request, "ip", "agent"));

        verify(passwordEncoder).matches("wrong-password", "dummy-hash");
        verifyNoInteractions(loginAttemptService, refreshTokenService, jwtService);
    }

    @Test
    void loginWithWrongPasswordRecordsFailureAndRejects() {
        when(userService.findOptionalByIdentifier(LOGIN.identifier())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(LOGIN.password(), user.getPasswordHash())).thenReturn(false);

        assertAuthCode(AuthCode.INVALID_CREDENTIALS, () -> authService.login(LOGIN, "ip", "agent"));

        verify(loginAttemptService).recordFailure(user);
        verifyNoInteractions(refreshTokenService, jwtService);
    }

    @Test
    void wrongPasswordOnLockedOrDisabledAccountDoesNotRevealAccountState() {
        when(userService.findOptionalByIdentifier(LOGIN.identifier())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(LOGIN.password(), user.getPasswordHash())).thenReturn(false);
        user.setStatus(UserStatus.DISABLED.name());

        assertAuthCode(AuthCode.INVALID_CREDENTIALS, () -> authService.login(LOGIN, "ip", "agent"));

        verify(loginAttemptService, never()).isLocked(any());
    }

    @Test
    void loginRejectsLockedAccount() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(true);

        assertAuthCode(AuthCode.ACCOUNT_LOCKED, () -> authService.login(LOGIN, "ip", "agent"));

        verify(loginAttemptService, never()).recordSuccess(any());
        verifyNoInteractions(refreshTokenService, jwtService);
    }

    @Test
    void loginRejectsDisabledAccount() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        user.setStatus(UserStatus.DISABLED.name());

        assertAuthCode(AuthCode.ACCOUNT_DISABLED, () -> authService.login(LOGIN, "ip", "agent"));

        verifyNoInteractions(refreshTokenService, jwtService);
    }

    @Test
    void loginRejectsUnverifiedEmail() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        user.setEmailVerified(false);

        assertAuthCode(AuthCode.EMAIL_NOT_VERIFIED, () -> authService.login(LOGIN, "ip", "agent"));

        verifyNoInteractions(refreshTokenService, jwtService);
    }

    @Test
    void loginRejectsNullEmailVerifiedFlag() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        user.setEmailVerified(null);

        assertAuthCode(AuthCode.EMAIL_NOT_VERIFIED, () -> authService.login(LOGIN, "ip", "agent"));
    }

    @Test
    void loginSucceedsWhenStatusIsLockedButTheLockHasExpired() {
        user.setStatus(UserStatus.LOCKED.name());
        stubSuccessfulLogin("alice@example.com");
        when(refreshTokenService.issue(any(), any(), any())).thenReturn(issuedToken("r"));

        assertDoesNotThrow(() -> authService.login(LOGIN, "ip", "agent"));
        verify(loginAttemptService).recordSuccess(user);
    }

    @Test
    void subSecondAccessTokenTtlStillProducesOneSecondExpiry() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        when(jwtProperties.accessTokenTtl()).thenReturn(Duration.ofMillis(999));
        when(jwtService.generateAccessToken(user)).thenReturn("access");
        when(refreshTokenService.issue(any(), anyString(), anyString())).thenReturn(issuedToken("refresh"));

        assertEquals(1, authService.login(LOGIN, "ip", "agent").expiresIn());
    }

    @Test
    void zeroAccessTokenTtlStillProducesOneSecondExpiry() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        when(jwtProperties.accessTokenTtl()).thenReturn(Duration.ZERO);
        when(jwtService.generateAccessToken(user)).thenReturn("access");
        when(refreshTokenService.issue(any(), anyString(), anyString())).thenReturn(issuedToken("refresh"));

        assertEquals(1, authService.login(LOGIN, "ip", "agent").expiresIn());
    }

    @Test
    void fifteenMinuteTtlIs900Seconds() {
        stubPasswordMatches();
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        when(jwtProperties.accessTokenTtl()).thenReturn(Duration.ofMinutes(15));
        when(jwtService.generateAccessToken(user)).thenReturn("access");
        when(refreshTokenService.issue(any(), anyString(), anyString())).thenReturn(issuedToken("refresh"));

        assertEquals(900, authService.login(LOGIN, "ip", "agent").expiresIn());
    }

    // ------------------------------------------------------------ refresh

    @Test
    void refreshRotatesTokenAndReturnsAccessToken() {
        when(refreshTokenService.rotate("refresh-token", "10.0.0.1", "agent")).thenReturn(issuedToken("rotated-refresh"));
        when(userService.findById(42L)).thenReturn(user);
        when(jwtProperties.accessTokenTtl()).thenReturn(Duration.ofSeconds(30));
        when(jwtService.generateAccessToken(user)).thenReturn("new-access");

        TokenResponse response = authService.refresh(REFRESH, "10.0.0.1", "agent");

        assertEquals(new TokenResponse("new-access", "rotated-refresh", "Bearer", 30), response);
        verify(refreshTokenService, never()).revokeAll(anyLong(), any());
    }

    @Test
    void refreshPropagatesInvalidTokenWithoutTouchingTheUser() {
        when(refreshTokenService.rotate(anyString(), anyString(), anyString()))
                .thenThrow(new AuthException(AuthCode.INVALID_REFRESH_TOKEN));

        assertAuthCode(AuthCode.INVALID_REFRESH_TOKEN, () -> authService.refresh(REFRESH, "ip", "agent"));

        verifyNoInteractions(userService, jwtService);
    }

    @Test
    void refreshRejectsDisabledUserAndRevokesAllTokens() {
        when(refreshTokenService.rotate(anyString(), anyString(), anyString())).thenReturn(issuedToken("rotated"));
        when(userService.findById(42L)).thenReturn(user);
        user.setStatus(UserStatus.DISABLED.name());

        assertAuthCode(AuthCode.INVALID_REFRESH_TOKEN, () -> authService.refresh(REFRESH, "ip", "agent"));

        verify(refreshTokenService).revokeAll(42L, RevokeReason.ACCOUNT_STATE_INVALID);
        verifyNoInteractions(jwtService);
    }

    @Test
    void refreshRejectsUnverifiedUserAndRevokesAllTokens() {
        when(refreshTokenService.rotate(anyString(), anyString(), anyString())).thenReturn(issuedToken("rotated"));
        when(userService.findById(42L)).thenReturn(user);
        user.setEmailVerified(false);

        assertAuthCode(AuthCode.INVALID_REFRESH_TOKEN, () -> authService.refresh(REFRESH, "ip", "agent"));

        verify(refreshTokenService).revokeAll(42L, RevokeReason.ACCOUNT_STATE_INVALID);
    }

    // ------------------------------------------------------------ logout / profile

    @Test
    void logoutRevokesOneTokenAndLogoutAllRevokesEveryToken() {
        authService.logout(REFRESH);
        authService.logoutAll(42L);

        verify(refreshTokenService).revoke("refresh-token", RevokeReason.LOGOUT);
        verify(refreshTokenService).revokeAll(42L, RevokeReason.LOGOUT_ALL);
    }

    @Test
    void getCurrentUserMapsRolesAndPermissionsSortedAndDistinct() {
        Permission read = TestFixtures.permission(1L, "read:x", 0);
        Permission write = TestFixtures.permission(2L, "write:x", 0);
        Role admin = TestFixtures.role(1L, "ADMIN", 500, write, read);
        Role basic = TestFixtures.role(2L, "USER", 1, read);
        user.getRoles().add(admin);
        user.getRoles().add(basic);
        when(userService.findById(42L)).thenReturn(user);

        UserResponse response = authService.getCurrentUser(42L);

        assertEquals(42L, response.id());
        assertEquals("alice", response.username());
        assertTrue(response.emailVerified());
        assertFalse(response.mfaEnabled());
        assertEquals(List.of("ADMIN", "USER"), response.roles());
        assertEquals(List.of("read:x", "write:x"), response.permissions());
    }

    @Test
    void getCurrentUserTreatsNullFlagsAsFalse() {
        user.setEmailVerified(null);
        user.setMfaEnabled(null);
        when(userService.findById(42L)).thenReturn(user);

        UserResponse response = authService.getCurrentUser(42L);

        assertFalse(response.emailVerified());
        assertFalse(response.mfaEnabled());
    }

    // ------------------------------------------------------------ change password

    @Test
    void changePasswordUpdatesPasswordAndRevokesSessions() {
        ChangePasswordRequest request = new ChangePasswordRequest("old-password", "new-very-secure-password");
        when(userService.findById(42L)).thenReturn(user);
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        when(passwordEncoder.matches("old-password", "stored-hash")).thenReturn(true);

        authService.changePassword(request, 42L);

        verify(userService).updatePassword(user, "new-very-secure-password");
        verify(refreshTokenService).revokeAll(42L, RevokeReason.PASSWORD_CHANGED);
    }

    @Test
    void changePasswordRejectsWrongOldPasswordWithoutChangingAnything() {
        ChangePasswordRequest request = new ChangePasswordRequest("wrong-password", "new-very-secure-password");
        when(userService.findById(42L)).thenReturn(user);
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        when(passwordEncoder.matches("wrong-password", "stored-hash")).thenReturn(false);

        assertAuthCode(AuthCode.INVALID_CREDENTIALS, () -> authService.changePassword(request, 42L));

        verify(userService, never()).updatePassword(any(), anyString());
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void changePasswordRejectsLockedDisabledAndUnverifiedAccountsBeforeCheckingThePassword() {
        ChangePasswordRequest request = new ChangePasswordRequest("old", "new-very-secure-password");
        when(userService.findById(42L)).thenReturn(user);

        when(loginAttemptService.isLocked(user)).thenReturn(true);
        assertAuthCode(AuthCode.ACCOUNT_LOCKED, () -> authService.changePassword(request, 42L));

        when(loginAttemptService.isLocked(user)).thenReturn(false);
        user.setStatus(UserStatus.DISABLED.name());
        assertAuthCode(AuthCode.ACCOUNT_DISABLED, () -> authService.changePassword(request, 42L));

        user.setStatus(UserStatus.ACTIVE.name());
        user.setEmailVerified(false);
        assertAuthCode(AuthCode.EMAIL_NOT_VERIFIED, () -> authService.changePassword(request, 42L));

        verify(passwordEncoder, never()).matches(eq("old"), anyString());
        verify(userService, never()).updatePassword(any(), anyString());
    }

    // ------------------------------------------------------------ forgot / reset password

    @Test
    void requestPasswordResetIsSilentForUnknownUser() {
        when(userService.findOptionalByIdentifier("missing@example.com")).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> authService.requestPasswordReset("missing@example.com"));

        verifyNoInteractions(verificationService);
    }

    @Test
    void requestPasswordResetIsSilentForDisabledUser() {
        user.setStatus(UserStatus.DISABLED.name());
        when(userService.findOptionalByIdentifier("alice@example.com")).thenReturn(Optional.of(user));

        assertDoesNotThrow(() -> authService.requestPasswordReset("alice@example.com"));

        verifyNoInteractions(verificationService);
    }

    @Test
    void requestPasswordResetIssuesTokenForEnabledUser() {
        when(userService.findOptionalByIdentifier("alice@example.com")).thenReturn(Optional.of(user));

        authService.requestPasswordReset("alice@example.com");

        verify(verificationService).issueToken(user, Purpose.PASSWORD_RESET);
    }

    @Test
    void requestPasswordResetAlsoWorksForLockedAndUnverifiedUsers() {
        user.setStatus(UserStatus.LOCKED.name());
        user.setEmailVerified(false);
        when(userService.findOptionalByIdentifier("alice@example.com")).thenReturn(Optional.of(user));

        authService.requestPasswordReset("alice@example.com");

        verify(verificationService).issueToken(user, Purpose.PASSWORD_RESET);
    }

    @Test
    void resetPasswordConsumesTokenUpdatesPasswordAndRevokesSessions() {
        ResetPasswordRequest request = new ResetPasswordRequest("reset-token", "new-very-secure-password");
        when(verificationService.consumePasswordReset("reset-token")).thenReturn(user);

        authService.resetPassword(request);

        verify(userService).updatePassword(user, "new-very-secure-password");
        verify(refreshTokenService).revokeAll(42L, RevokeReason.PASSWORD_CHANGED);
    }

    @Test
    void resetPasswordRejectsDisabledUserWithoutChangingPassword() {
        user.setStatus(UserStatus.DISABLED.name());
        when(verificationService.consumePasswordReset("reset-token")).thenReturn(user);

        assertAuthCode(AuthCode.ACCOUNT_DISABLED,
                () -> authService.resetPassword(new ResetPasswordRequest("reset-token", "new-password-123")));

        verify(userService, never()).updatePassword(any(), anyString());
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void resetPasswordWithInvalidTokenPropagatesAndChangesNothing() {
        when(verificationService.consumePasswordReset("bad")).thenThrow(new AuthException(AuthCode.INVALID_REFRESH_TOKEN));

        assertAuthCode(AuthCode.INVALID_REFRESH_TOKEN,
                () -> authService.resetPassword(new ResetPasswordRequest("bad", "new-password-123")));

        verifyNoInteractions(userService, refreshTokenService);
    }

    // ------------------------------------------------------------ helpers

    private void stubPasswordMatches() {
        when(userService.findOptionalByIdentifier(LOGIN.identifier())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(LOGIN.password(), user.getPasswordHash())).thenReturn(true);
    }

    private void stubSuccessfulLogin(String identifier) {
        when(userService.findOptionalByIdentifier(identifier)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("correct-password", user.getPasswordHash())).thenReturn(true);
        when(loginAttemptService.isLocked(user)).thenReturn(false);
        when(jwtProperties.accessTokenTtl()).thenReturn(Duration.ofMinutes(10));
        when(jwtService.generateAccessToken(user)).thenReturn("access-token");
    }

    private RefreshTokenService.IssuedToken issuedToken(String rawToken) {
        RefreshToken entity = RefreshToken.builder().userId(42L).familyId(7L).build();
        return new RefreshTokenService.IssuedToken(rawToken, entity);
    }

    private void assertAuthCode(AuthCode expected, Executable action) {
        AuthException exception = assertThrows(AuthException.class, action);
        assertEquals(expected, exception.getErrorCode());
    }
}

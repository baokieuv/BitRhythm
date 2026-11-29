package com.bit_rhythm.auth_service.auth;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.auth_service.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class LoginAttemptServiceTest {

    @Mock private UserRepository userRepository;
    @InjectMocks private LoginAttemptService service;

    private User user;

    @BeforeEach
    void setUp() {
        user = TestFixtures.alice();
    }

    // isLocked

    @Test
    void notLockedWhenLockedUntilIsNull() {
        assertFalse(service.isLocked(user));
    }

    @Test
    void lockedWhenLockedUntilIsInTheFuture() {
        user.setLockedUntil(LocalDateTime.now().plusMinutes(1));
        assertTrue(service.isLocked(user));
    }

    @Test
    void notLockedWhenLockedUntilIsInThePast() {
        user.setLockedUntil(LocalDateTime.now().minusSeconds(1));
        assertFalse(service.isLocked(user));
    }

    // recordFailure

    @Test
    void firstFailureIncrementsCounterWithoutLocking() {
        service.recordFailure(user);

        assertEquals(1, user.getFailedLoginAttempts());
        assertNull(user.getLockedUntil());
        assertEquals(UserStatus.ACTIVE.name(), user.getStatus());
        verify(userRepository).save(user);
    }

    @Test
    void nullCounterIsTreatedAsZero() {
        user.setFailedLoginAttempts(null);
        service.recordFailure(user);
        assertEquals(1, user.getFailedLoginAttempts());
    }

    @Test
    void fourthFailureDoesNotLockYet() {
        user.setFailedLoginAttempts(3);
        service.recordFailure(user);

        assertEquals(4, user.getFailedLoginAttempts());
        assertNull(user.getLockedUntil());
        assertEquals(UserStatus.ACTIVE.name(), user.getStatus());
    }

    @Test
    void fifthFailureLocksTheAccountForFifteenMinutes() {
        user.setFailedLoginAttempts(4);
        LocalDateTime before = LocalDateTime.now();

        service.recordFailure(user);

        assertEquals(5, user.getFailedLoginAttempts());
        assertEquals(UserStatus.LOCKED.name(), user.getStatus());
        assertNotNull(user.getLockedUntil());
        assertFalse(user.getLockedUntil().isBefore(before.plusMinutes(15)));
        assertFalse(user.getLockedUntil().isAfter(LocalDateTime.now().plusMinutes(15).plusSeconds(1)));
        assertTrue(service.isLocked(user));
        verify(userRepository).save(user);
    }

    @Test
    void failuresBeyondTheThresholdKeepTheAccountLocked() {
        user.setFailedLoginAttempts(9);
        service.recordFailure(user);

        assertEquals(10, user.getFailedLoginAttempts());
        assertEquals(UserStatus.LOCKED.name(), user.getStatus());
        assertTrue(service.isLocked(user));
    }

    // recordSuccess

    @Test
    void successResetsCounterLockStatusAndSetsLastLogin() {
        user.setFailedLoginAttempts(3);
        user.setLockedUntil(LocalDateTime.now().minusMinutes(1));
        user.setStatus(UserStatus.LOCKED.name());
        LocalDateTime before = LocalDateTime.now();

        service.recordSuccess(user);

        assertEquals(0, user.getFailedLoginAttempts());
        assertNull(user.getLockedUntil());
        assertEquals(UserStatus.ACTIVE.name(), user.getStatus());
        assertFalse(user.getLastLoginAt().isBefore(before));
        verify(userRepository).save(user);
    }
}

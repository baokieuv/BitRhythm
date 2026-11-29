package com.bit_rhythm.auth_service.event;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.enums.Purpose;
import com.bit_rhythm.auth_service.common.enums.UserEventType;
import com.bit_rhythm.auth_service.config.AppProperties;
import com.bit_rhythm.auth_service.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserEventPublisherTest {

    @Mock private AuthOutboxRepository outboxRepository;
    private UserEventPublisher publisher;
    private User user;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(Duration.ofHours(24),
                "http://app/verify-email", "http://app/reset-password",
                new AppProperties.Topics("notification.events", "auth.events"),
                new AppProperties.Admin("e", "u", "p"), new AppProperties.RateLimit(false, List.of()));
        publisher = new UserEventPublisher(outboxRepository, props);
        user = TestFixtures.alice();
    }

    private AuthOutboxEntity savedEntity() {
        ArgumentCaptor<AuthOutboxEntity> captor = ArgumentCaptor.forClass(AuthOutboxEntity.class);
        verify(outboxRepository).save(captor.capture());
        return captor.getValue();
    }

    // ------------------------------------------------------------ verification / reset notifications

    @Test
    void emailVerificationCreatesANotificationOutboxRow() {
        publisher.publishVerificationNotification(user, "raw-token", Purpose.EMAIL_VERIFICATION);

        AuthOutboxEntity entity = savedEntity();
        assertEquals("NOTIFICATION", entity.getAggregateType());
        assertEquals("42", entity.getAggregateId());
        assertEquals("EMAIL_VERIFICATION_REQUESTED", entity.getEventType());
        assertEquals(0, entity.isProcessed());
        assertNotNull(entity.getCreatedAt());
        String payload = entity.getPayload();
        assertTrue(payload.contains("EMAIL_VERIFICATION_REQUESTED"), payload);
        assertTrue(payload.contains("http://app/verify-email?token=raw-token"), payload);
        assertTrue(payload.contains("verifyUrl"), payload);
        assertTrue(payload.contains("alice@example.com"), payload);
        assertTrue(payload.contains("auth-service"), payload);
        assertFalse(payload.contains("resetUrl"), payload);
    }

    @Test
    void passwordResetUsesTheResetUrlAndEventType() {
        publisher.publishVerificationNotification(user, "raw-token", Purpose.PASSWORD_RESET);

        AuthOutboxEntity entity = savedEntity();
        assertEquals("PASSWORD_RESET_REQUESTED", entity.getEventType());
        assertTrue(entity.getPayload().contains("http://app/reset-password?token=raw-token"), entity.getPayload());
        assertTrue(entity.getPayload().contains("resetUrl"), entity.getPayload());
        assertFalse(entity.getPayload().contains("verifyUrl"), entity.getPayload());
    }

    @Test
    void tokenIsUrlEncodedInTheLink() {
        publisher.publishVerificationNotification(user, "a+b/c=d e", Purpose.EMAIL_VERIFICATION);

        String payload = savedEntity().getPayload();
        assertTrue(payload.contains("token=a%2Bb%2Fc%3Dd+e"), payload);
    }

    @Test
    void usernameIsOmittedWhenNull() {
        user.setUsername(null);

        publisher.publishVerificationNotification(user, "t", Purpose.EMAIL_VERIFICATION);

        assertFalse(savedEntity().getPayload().contains("\"username\""));
    }

    @Test
    void verificationNotificationWrapsOutboxFailures() {
        when(outboxRepository.save(any())).thenThrow(new RuntimeException("db down"));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> publisher.publishVerificationNotification(user, "t", Purpose.EMAIL_VERIFICATION));
        assertNotNull(ex.getCause());
    }

    // ------------------------------------------------------------ user events

    @Test
    void userRegisteredEventGoesToTheUserAggregate() {
        publisher.publishUserEvent(user, UserEventType.USER_REGISTERED);

        AuthOutboxEntity entity = savedEntity();
        assertEquals("USER", entity.getAggregateType());
        assertEquals("42", entity.getAggregateId());
        assertEquals("USER_REGISTERED", entity.getEventType());
        assertEquals(0, entity.isProcessed());
        assertTrue(entity.getPayload().contains("\"userId\":42"), entity.getPayload());
        assertTrue(entity.getPayload().contains("alice@example.com"), entity.getPayload());
        assertTrue(entity.getPayload().contains("USER_REGISTERED"), entity.getPayload());
    }

    @Test
    void otherUserEventTypesAreSupported() {
        publisher.publishUserEvent(user, UserEventType.USER_DISABLED);
        publisher.publishUserEvent(user, UserEventType.USER_DELETED);

        ArgumentCaptor<AuthOutboxEntity> captor = ArgumentCaptor.forClass(AuthOutboxEntity.class);
        verify(outboxRepository, times(2)).save(captor.capture());
        assertEquals("USER_DISABLED", captor.getAllValues().get(0).getEventType());
        assertEquals("USER_DELETED", captor.getAllValues().get(1).getEventType());
    }

    @Test
    void everyEventHasAUniqueEventId() {
        publisher.publishUserEvent(user, UserEventType.USER_REGISTERED);
        publisher.publishUserEvent(user, UserEventType.USER_REGISTERED);

        ArgumentCaptor<AuthOutboxEntity> captor = ArgumentCaptor.forClass(AuthOutboxEntity.class);
        verify(outboxRepository, times(2)).save(captor.capture());
        assertNotEquals(captor.getAllValues().get(0).getPayload(), captor.getAllValues().get(1).getPayload());
    }

    @Test
    void userEventWrapsOutboxFailures() {
        when(outboxRepository.save(any())).thenThrow(new RuntimeException("db down"));

        assertThrows(IllegalStateException.class, () -> publisher.publishUserEvent(user, UserEventType.USER_REGISTERED));
    }
}

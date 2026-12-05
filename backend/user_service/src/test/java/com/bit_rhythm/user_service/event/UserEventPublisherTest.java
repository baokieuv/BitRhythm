package com.bit_rhythm.user_service.event;

import com.bit_rhythm.user_service.event.outbox.UserOutboxEntity;
import com.bit_rhythm.user_service.event.outbox.UserOutboxRepository;
import com.bit_rhythm.user_service.profile.UserProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.MDC;

import static com.bit_rhythm.user_service.support.TestFixtures.profile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * These tests call the publisher as a plain object, so @Transactional(MANDATORY) is NOT enforced here. That needs a
 * Spring context (see the integration-test suggestions).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserEventPublisherTest {

    @Mock UserOutboxRepository outboxRepository;
    UserEventPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new UserEventPublisher(outboxRepository);
        MDC.put("correlationId", "corr-123");
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    private UserOutboxEntity saved() {
        ArgumentCaptor<UserOutboxEntity> c = ArgumentCaptor.forClass(UserOutboxEntity.class);
        verify(outboxRepository).save(c.capture());
        return c.getValue();
    }

    // ---------------------------------------------------------------- NEW_FOLLOWER

    @Test
    void newFollower_rowTargetsTheNotificationTopic_keyedByTheRecipient_notYetProcessed() {
        publisher.publishNewFollower(profile(1, "Ann"), 2L, "vi");

        UserOutboxEntity row = saved();
        assertThat(row.getAggregateType()).isEqualTo("NOTIFICATION");
        assertThat(row.getAggregateId()).isEqualTo("2");
        assertThat(row.getEventType()).isEqualTo("NEW_FOLLOWER");
        assertThat(row.isProcessed()).isZero();
        assertThat(row.getCreatedAt()).isNotNull();
    }

    @Test
    void newFollower_payloadContainsTheContract() {
        publisher.publishNewFollower(profile(1, "Ann"), 2L, "vi");

        String json = saved().getPayload();
        assertThat(json)
                .contains("\"eventId\":\"follow:1:2\"")          // deterministic: follow/unfollow/follow notifies once
                .contains("\"eventType\":\"NEW_FOLLOWER\"")
                .contains("\"version\":1")
                .contains("\"actorName\":\"Ann\"")
                .contains("\"actorId\":1")
                .contains("\"locale\":\"vi\"")
                .contains("\"source\":\"user-service\"")
                .contains("\"correlationId\":\"corr-123\"");
    }

    @Test
    void newFollower_hasNoEmail_inAppOnly() {
        publisher.publishNewFollower(profile(1, "Ann"), 2L, "en");
        assertThat(saved().getPayload()).doesNotContain("Ann@example.com");
    }

    @Test
    void newFollower_sameFollowerAndFollowee_alwaysProducesTheSameEventId() {
        ArgumentCaptor<UserOutboxEntity> c = ArgumentCaptor.forClass(UserOutboxEntity.class);

        publisher.publishNewFollower(profile(1, "Ann"), 2L, "en");
        publisher.publishNewFollower(profile(1, "Ann"), 2L, "en");

        verify(outboxRepository, org.mockito.Mockito.times(2)).save(c.capture());
        assertThat(c.getAllValues().get(0).getPayload()).contains("\"eventId\":\"follow:1:2\"");
        assertThat(c.getAllValues().get(1).getPayload()).contains("\"eventId\":\"follow:1:2\"");
    }

    @Test
    void newFollower_withoutCorrelationIdInMdc_stillPublishes() {
        MDC.clear();
        publisher.publishNewFollower(profile(1, "Ann"), 2L, "en");
        assertThat(saved().getPayload()).contains("\"eventType\":\"NEW_FOLLOWER\"");
    }

    @Test
    void newFollower_outboxFailure_isWrappedInIllegalState_soTheTransactionRollsBack() {
        when(outboxRepository.save(any(UserOutboxEntity.class))).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> publisher.publishNewFollower(profile(1, "Ann"), 2L, "en"))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(RuntimeException.class);
    }

    // ---------------------------------------------------------------- ARTIST_VERIFICATION_RESULT

    @Test
    void artistVerificationResult_rowAndPayload() {
        publisher.publishArtistVerificationResult(profile(5, "Eve"), "APPROVED", "welcome");

        UserOutboxEntity row = saved();
        assertThat(row.getAggregateType()).isEqualTo("NOTIFICATION");
        assertThat(row.getAggregateId()).isEqualTo("5");
        assertThat(row.getEventType()).isEqualTo("ARTIST_VERIFICATION_RESULT");
        assertThat(row.isProcessed()).isZero();
        assertThat(row.getPayload())
                .contains("\"eventType\":\"ARTIST_VERIFICATION_RESULT\"")
                .contains("\"result\":\"APPROVED\"")
                .contains("\"note\":\"welcome\"")
                .contains("Eve@example.com")                       // email is delivered for this one
                .contains("\"userId\":5");
        assertThat(row.getPayload()).containsPattern("\"eventId\":\"artist_verification:\\d+:5\"");
    }

    @Test
    void artistVerificationResult_nullNote_isAllowed() {
        publisher.publishArtistVerificationResult(profile(5, "Eve"), "REJECTED", null);
        assertThat(saved().getPayload()).contains("\"result\":\"REJECTED\"");
    }

    @Test
    void artistVerificationResult_outboxFailure_isWrapped() {
        when(outboxRepository.save(any(UserOutboxEntity.class))).thenThrow(new RuntimeException("db down"));
        UserProfile p = profile(5, "Eve");

        assertThatThrownBy(() -> publisher.publishArtistVerificationResult(p, "APPROVED", null))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---------------------------------------------------------------- USER_BLOCKED

    @Test
    void userBlocked_goesToTheUserTopic_keyedByTheBlockedUser() {
        publisher.publishUserBlockedEvent(1L, 2L, true);

        UserOutboxEntity row = saved();
        assertThat(row.getAggregateType()).isEqualTo("USER");
        assertThat(row.getAggregateId()).isEqualTo("2");
        assertThat(row.getEventType()).isEqualTo("USER_BLOCKED");
        assertThat(row.isProcessed()).isZero();
        assertThat(row.getPayload())
                .contains("\"blockerId\":1")
                .contains("\"blockedId\":2")
                .contains("\"eventType\":\"USER_BLOCKED\"")
                .contains("\"correlationId\":\"corr-123\"");
        assertThat(row.getPayload()).containsPattern("\"eventId\":\"user_blocked:\\d+:2:1\"");
    }

    @Test
    void userBlocked_unblockCarriesTheFlagFalse() {
        publisher.publishUserBlockedEvent(1L, 2L, false);
        // the record component is "isBlocked"; its JSON name depends on the serializer: accept either spelling
        assertThat(saved().getPayload()).containsPattern("\"(isBlocked|blocked)\":false");
    }

    @Test
    void userBlocked_blockCarriesTheFlagTrue() {
        publisher.publishUserBlockedEvent(1L, 2L, true);
        assertThat(saved().getPayload()).containsPattern("\"(isBlocked|blocked)\":true");
    }

    @Test
    void userBlocked_outboxFailure_isWrapped() {
        when(outboxRepository.save(any(UserOutboxEntity.class))).thenThrow(new RuntimeException("db down"));
        assertThatThrownBy(() -> publisher.publishUserBlockedEvent(1L, 2L, true)).isInstanceOf(IllegalStateException.class);
    }
}

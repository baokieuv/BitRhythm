package com.bit_rhythm.notification_service.inbox.realtime;

import com.bit_rhythm.notification_service.core.NotificationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RealtimeBroadcasterTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RealtimeBroadcaster broadcaster = new RealtimeBroadcaster(redis);

    @Test
    void publishesOnTheChannelOfTheUserWithIdAndType() {
        broadcaster.publish(42L, 7L, NotificationType.NEW_FOLLOWER);

        verify(redis).convertAndSend("inbox:42", "{\"id\":7,\"type\":\"NEW_FOLLOWER\"}");
    }

    @Test
    void channelPrefixMatchesWhatTheListenerSubscribesTo() {
        assertThat(RealtimeBroadcaster.CHANNEL_PREFIX).isEqualTo("inbox:");
    }

    @Test
    void bigIdsAreNotFormattedWithSeparators() {
        broadcaster.publish(9_999_999_999L, 1_234_567L, NotificationType.PASSWORD_CHANGED);

        verify(redis).convertAndSend("inbox:9999999999", "{\"id\":1234567,\"type\":\"PASSWORD_CHANGED\"}");
    }

    @ParameterizedTest
    @EnumSource(NotificationType.class)
    void everyTypeProducesWellFormedJson(NotificationType type) {
        broadcaster.publish(1L, 2L, type);

        ArgumentCaptor<Object> json = ArgumentCaptor.forClass(Object.class);
        verify(redis).convertAndSend(anyString(), json.capture());
        assertThat((String) json.getValue()).matches("\\{\"id\":2,\"type\":\"[A-Z_]+\"}");
    }

    @Test
    void redisFailureIsPropagated() {
        when(redis.convertAndSend(anyString(), any(Object.class))).thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> broadcaster.publish(1L, 2L, NotificationType.NEW_FOLLOWER))
                .isInstanceOf(IllegalStateException.class);
    }
}

package com.bit_rhythm.notification_service.core;

import com.bit_rhythm.notification_service.channel.Channel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.bit_rhythm.notification_service.support.TestData.recipient;
import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

class ChannelResolverTest {

    private final ChannelResolver resolver = new ChannelResolver();

    private NotificationRequest req(NotificationType type, Long userId, String email) {
        return request(type, recipient(userId, email, "en"), Map.of());
    }

    // ---------- happy cases ----------

    @Test
    void fullRecipientGetsAllDefaultChannelsInOrder() {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_CHANGED, 1L, "a@b.com")))
                .containsExactly(Channel.EMAIL, Channel.IN_APP);
    }

    @Test
    void emailOnlyTypeGoesToEmail() {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_RESET_REQUESTED, 1L, "a@b.com")))
                .containsExactly(Channel.EMAIL);
    }

    @Test
    void inAppOnlyTypeGoesToInApp() {
        assertThat(resolver.resolve(req(NotificationType.NEW_FOLLOWER, 1L, "a@b.com")))
                .containsExactly(Channel.IN_APP);
    }

    // ---------- edge cases: missing contact data ----------

    @Test
    void nullEmailRemovesEmailChannel() {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_CHANGED, 1L, null)))
                .containsExactly(Channel.IN_APP);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t"})
    void blankEmailRemovesEmailChannel(String blank) {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_CHANGED, 1L, blank)))
                .containsExactly(Channel.IN_APP);
    }

    @Test
    void nullUserIdRemovesInAppChannel() {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_CHANGED, null, "a@b.com")))
                .containsExactly(Channel.EMAIL);
    }

    @Test
    void emailTypeStillWorksForAnonymousRecipient() {
        // e.g. email verification before the account has an id in this service's view
        assertThat(resolver.resolve(req(NotificationType.EMAIL_VERIFICATION_REQUESTED, null, "a@b.com")))
                .containsExactly(Channel.EMAIL);
    }

    @Test
    void noEmailAndNoUserIdLeavesNothingToDeliver() {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_CHANGED, null, null))).isEmpty();
    }

    @Test
    void emailOnlyTypeWithoutEmailLeavesNothing() {
        assertThat(resolver.resolve(req(NotificationType.PASSWORD_RESET_REQUESTED, 1L, " "))).isEmpty();
    }

    @Test
    void inAppOnlyTypeWithoutUserIdLeavesNothingEvenWithEmail() {
        assertThat(resolver.resolve(req(NotificationType.NEW_FOLLOWER, null, "a@b.com"))).isEmpty();
    }

    // ---------- edge cases: safety ----------

    @Test
    void resolvingDoesNotChangeTheTypesDefaultList() {
        resolver.resolve(req(NotificationType.PASSWORD_CHANGED, null, null));
        assertThat(NotificationType.PASSWORD_CHANGED.defaultChannels()).containsExactly(Channel.EMAIL, Channel.IN_APP);
    }

    @Test
    void sameInputGivesSameResultOnEveryCall() {
        NotificationRequest request = req(NotificationType.PASSWORD_CHANGED, 1L, "a@b.com");
        assertThat(resolver.resolve(request)).isEqualTo(resolver.resolve(request));
    }

    @Test
    void returnedListIsACopyTheCallerMayModify() {
        var channels = resolver.resolve(req(NotificationType.PASSWORD_CHANGED, 1L, "a@b.com"));
        channels.clear();   // must not throw (it is an ArrayList, not the immutable List.of)
        assertThat(channels).isEmpty();
    }

    @Test
    void nullRecipientIsNotSupported() {
        NotificationRequest request = request(NotificationType.PASSWORD_CHANGED, null, Map.of());
        assertThatThrownBy(() -> resolver.resolve(request)).isInstanceOf(NullPointerException.class);
    }
}

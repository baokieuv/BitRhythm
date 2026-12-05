package com.bit_rhythm.notification_service.channel.inapp;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.channel.DeliveryResult;
import com.bit_rhythm.notification_service.channel.RenderedContent;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.inbox.InboxNotification;
import com.bit_rhythm.notification_service.inbox.InboxService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.bit_rhythm.notification_service.support.TestData.recipient;
import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InAppChannelSenderTest {

    private final InboxService inboxService = mock(InboxService.class);
    private final InAppChannelSender sender = new InAppChannelSender(inboxService);

    private static InboxNotification saved(Long id) {
        InboxNotification n = new InboxNotification();
        n.setId(id);
        return n;
    }

    @Test
    void handlesTheInAppChannel() {
        assertThat(sender.channel()).isEqualTo(Channel.IN_APP);
    }

    @Test
    void storesTheRenderedTitleAndBodyInTheUsersInbox() {
        when(inboxService.create(any(), any(), any(), any())).thenReturn(saved(77L));

        DeliveryResult result = sender.send(
                request(NotificationType.NEW_FOLLOWER, recipient(42L, null, "en"), Map.of()),
                RenderedContent.inApp("New follower", "Alice started following you"));

        verify(inboxService).create(42L, NotificationType.NEW_FOLLOWER, "New follower", "Alice started following you");
        assertThat(result).isEqualTo(new DeliveryResult("inbox", "77"));
    }

    @Test
    void emptyBodyIsPassedThrough() {
        when(inboxService.create(any(), any(), any(), eq(""))).thenReturn(saved(1L));

        sender.send(request(NotificationType.SYSTEM_ANNOUNCEMENT, recipient(1L, null, null), Map.of()),
                RenderedContent.inApp("Announcement", ""));

        verify(inboxService).create(1L, NotificationType.SYSTEM_ANNOUNCEMENT, "Announcement", "");
    }

    @Test
    void inboxFailureIsPropagatedForTheCallerToRecord() {
        IllegalStateException failure = new IllegalStateException("db down");
        when(inboxService.create(any(), any(), any(), any())).thenThrow(failure);

        assertThatThrownBy(() -> sender.send(
                request(NotificationType.NEW_FOLLOWER, recipient(1L, null, "en"), Map.of()),
                RenderedContent.inApp("t", "b"))).isSameAs(failure);
    }
}

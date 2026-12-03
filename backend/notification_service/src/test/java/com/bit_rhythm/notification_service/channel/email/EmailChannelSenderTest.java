package com.bit_rhythm.notification_service.channel.email;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.channel.DeliveryResult;
import com.bit_rhythm.notification_service.channel.RenderedContent;
import com.bit_rhythm.notification_service.core.NotificationType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static com.bit_rhythm.notification_service.support.TestData.recipient;
import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;

class EmailChannelSenderTest {

    private final EmailProvider provider = mock(EmailProvider.class);
    private final EmailChannelSender sender = new EmailChannelSender(provider);

    @Test
    void handlesTheEmailChannel() {
        assertThat(sender.channel()).isEqualTo(Channel.EMAIL);
    }

    @Test
    void sendsRecipientAddressSubjectAndHtmlThroughTheProvider() {
        when(provider.send(any())).thenReturn("msg-1");
        when(provider.name()).thenReturn("smtp");

        DeliveryResult result = sender.send(
                request(NotificationType.PASSWORD_CHANGED, recipient(1L, "john@example.com", "en"), Map.of()),
                RenderedContent.email("Subject", "<p>Body</p>"));

        ArgumentCaptor<EmailMessage> message = ArgumentCaptor.forClass(EmailMessage.class);
        verify(provider).send(message.capture());
        assertThat(message.getValue()).isEqualTo(new EmailMessage("john@example.com", "Subject", "<p>Body</p>"));
        assertThat(result).isEqualTo(new DeliveryResult("smtp", "msg-1"));
    }

    @Test
    void providerFailureIsPropagatedForTheCallerToRecord() {
        IllegalStateException failure = new IllegalStateException("down");
        when(provider.send(any())).thenThrow(failure);

        assertThatThrownBy(() -> sender.send(
                request(NotificationType.PASSWORD_CHANGED, recipient(1L, "john@example.com", "en"), Map.of()),
                RenderedContent.email("s", "b"))).isSameAs(failure);
    }
}

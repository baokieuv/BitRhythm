package com.bit_rhythm.notification_service.event;

import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationService;
import com.bit_rhythm.notification_service.core.NotificationType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;

class NotificationEventTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    /** The example from the Javadoc of NotificationEvent: this is the contract with the producers. */
    private static final String WIRE_EXAMPLE = """
            { "eventId": "uuid", "eventType": "EMAIL_VERIFICATION_REQUESTED", "version": 1,
              "occurredAt": "2026-11-08T10:15:30Z",
              "recipient": { "userId": 42, "email": "a@b.com", "locale": "vi" },
              "data": { "verifyUrl": "https://example.com/verify?t=1" },
              "metadata": { "source": "auth-service", "correlationId": "corr-1" } }
            """;

    @Test
    void wireExampleIsDeserialized() {
        NotificationEvent event = mapper.readValue(WIRE_EXAMPLE, NotificationEvent.class);

        assertThat(event.eventId()).isEqualTo("uuid");
        assertThat(event.eventType()).isEqualTo(NotificationType.EMAIL_VERIFICATION_REQUESTED);
        assertThat(event.version()).isEqualTo(1);
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-11-08T10:15:30Z"));
        assertThat(event.recipient().userId()).isEqualTo(42L);
        assertThat(event.recipient().email()).isEqualTo("a@b.com");
        assertThat(event.recipient().locale()).isEqualTo("vi");
        assertThat(event.data()).containsEntry("verifyUrl", "https://example.com/verify?t=1");
        assertThat(event.metadata().source()).isEqualTo("auth-service");
        assertThat(event.metadata().correlationId()).isEqualTo("corr-1");
    }

    @Test
    void eventWithoutDataAndMetadataIsStillReadable() {
        String json = "{\"eventId\":\"e1\",\"eventType\":\"NEW_FOLLOWER\",\"version\":1,\"recipient\":{\"userId\":1}}";

        NotificationEvent event = mapper.readValue(json, NotificationEvent.class);
        NotificationRequest request = NotificationRequest.from(event);

        assertThat(event.data()).isNull();
        assertThat(event.metadata()).isNull();
        assertThat(request.data()).isEmpty();
        assertThat(request.source()).isNull();
    }

    @Test
    void unknownEventTypeIsAReadError() {
        String json = "{\"eventId\":\"e1\",\"eventType\":\"SOMETHING_NEW\",\"version\":1,\"recipient\":{\"userId\":1}}";

        assertThatThrownBy(() -> mapper.readValue(json, NotificationEvent.class)).isInstanceOf(RuntimeException.class);
    }

    // ------------------------------------------------------------------ listener

    private final NotificationService notificationService = mock(NotificationService.class);
    private final NotificationEventListener listener = new NotificationEventListener(notificationService);

    @Test
    void listenerHandsTheEventToThePipelineAsARequest() {
        NotificationEvent event = mapper.readValue(WIRE_EXAMPLE, NotificationEvent.class);

        listener.onEvent(event);

        ArgumentCaptor<NotificationRequest> request = ArgumentCaptor.forClass(NotificationRequest.class);
        verify(notificationService).handle(request.capture());
        assertThat(request.getValue()).isEqualTo(NotificationRequest.from(event));
        assertThat(request.getValue().source()).isEqualTo("auth-service");
    }

    @Test
    void pipelineFailureIsRethrownSoTheKafkaErrorHandlerCanRetry() {
        IllegalStateException failure = new IllegalStateException("smtp down");
        doThrow(failure).when(notificationService).handle(any(NotificationRequest.class));
        NotificationEvent event = new NotificationEvent("e1", NotificationType.NEW_FOLLOWER, 1, null,
                new com.bit_rhythm.notification_service.core.Recipient(1L, null, null), Map.of(), null);

        assertThatThrownBy(() -> listener.onEvent(event)).isSameAs(failure);
    }
}

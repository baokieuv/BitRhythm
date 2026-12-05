package com.bit_rhythm.notification_service.core;

import com.bit_rhythm.notification_service.event.NotificationEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static com.bit_rhythm.notification_service.support.TestData.fullRecipient;
import static org.assertj.core.api.Assertions.assertThat;

class NotificationRequestTest {

    private static NotificationEvent event(Map<String, Object> data, NotificationEvent.Metadata metadata) {
        return new NotificationEvent("evt-9", NotificationType.PASSWORD_CHANGED, 1,
                Instant.parse("2026-11-08T10:15:30Z"), fullRecipient(), data, metadata);
    }

    @Test
    void copiesEveryFieldFromTheEvent() {
        Map<String, Object> data = Map.of("k", "v");
        NotificationRequest request = NotificationRequest.from(
                event(data, new NotificationEvent.Metadata("auth-service", "corr-1")));

        assertThat(request.eventId()).isEqualTo("evt-9");
        assertThat(request.type()).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThat(request.recipient()).isEqualTo(fullRecipient());
        assertThat(request.data()).isEqualTo(data);
        assertThat(request.source()).isEqualTo("auth-service");
    }

    @Test
    void nullDataBecomesEmptyMap() {
        NotificationRequest request = NotificationRequest.from(event(null, new NotificationEvent.Metadata("s", "c")));
        assertThat(request.data()).isNotNull().isEmpty();
    }

    @Test
    void nullMetadataGivesNullSource() {
        NotificationRequest request = NotificationRequest.from(event(Map.of(), null));
        assertThat(request.source()).isNull();
    }

    @Test
    void metadataWithoutSourceGivesNullSource() {
        NotificationRequest request = NotificationRequest.from(event(Map.of(), new NotificationEvent.Metadata(null, "c")));
        assertThat(request.source()).isNull();
    }

    @Test
    void nullEventTypeAndEventIdArePassedThroughUnchanged() {
        NotificationEvent broken = new NotificationEvent(null, null, 1, null, fullRecipient(), Map.of(), null);
        NotificationRequest request = NotificationRequest.from(broken);
        assertThat(request.eventId()).isNull();
        assertThat(request.type()).isNull();
    }
}

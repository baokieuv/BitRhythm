package com.bit_rhythm.notification_service.delivery;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.core.NotificationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryLogResponseTest {

    private static NotificationLog log(DeliveryStatus status, String payload) {
        NotificationLog log = NotificationLog.builder()
                .id(5L).eventId("evt-1").userId(42L)
                .type(NotificationType.PASSWORD_CHANGED).channel(Channel.EMAIL)
                .recipientMasked("j***@example.com").status(status).attempts(3)
                .provider("smtp").providerMessageId("mid-1")
                .errorCode("IllegalStateException").errorMessage("boom")
                .payload(payload).sentAt(Instant.parse("2026-11-08T10:15:30Z"))
                .build();
        ReflectionTestUtils.setField(log, "createdAt", Instant.parse("2026-11-08T10:00:00Z"));
        return log;
    }

    @Test
    void copiesEveryFieldOfTheLogRow() {
        DeliveryLogResponse r = DeliveryLogResponse.from(log(DeliveryStatus.FAILED, "{json}"));

        assertThat(r.id()).isEqualTo(5L);
        assertThat(r.eventId()).isEqualTo("evt-1");
        assertThat(r.userId()).isEqualTo(42L);
        assertThat(r.type()).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThat(r.channel()).isEqualTo(Channel.EMAIL);
        assertThat(r.recipient()).isEqualTo("j***@example.com");
        assertThat(r.status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(r.attempts()).isEqualTo(3);
        assertThat(r.provider()).isEqualTo("smtp");
        assertThat(r.providerMessageId()).isEqualTo("mid-1");
        assertThat(r.errorCode()).isEqualTo("IllegalStateException");
        assertThat(r.errorMessage()).isEqualTo("boom");
        assertThat(r.createdAt()).isEqualTo(Instant.parse("2026-11-08T10:00:00Z"));
        assertThat(r.sentAt()).isEqualTo(Instant.parse("2026-11-08T10:15:30Z"));
    }

    @Test
    void failedRowWithAStoredPayloadIsResendable() {
        assertThat(DeliveryLogResponse.from(log(DeliveryStatus.FAILED, "{json}")).resendable()).isTrue();
    }

    @Test
    void failedRowWithoutPayloadIsNotResendable() {
        assertThat(DeliveryLogResponse.from(log(DeliveryStatus.FAILED, null)).resendable()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = DeliveryStatus.class, names = {"PENDING", "SENT", "SKIPPED", "BOUNCED"})
    void onlyFailedRowsAreResendableWhateverThePayload(DeliveryStatus status) {
        assertThat(DeliveryLogResponse.from(log(status, "{json}")).resendable()).isFalse();
        assertThat(DeliveryLogResponse.from(log(status, null)).resendable()).isFalse();
    }

    @Test
    void theStoredPayloadIsNeverExposedToAdmins() {
        assertThat(DeliveryLogResponse.class.getRecordComponents())
                .extracting(c -> c.getName()).doesNotContain("payload");
        assertThat(DeliveryLogResponse.from(log(DeliveryStatus.FAILED, "{secret-link}")).toString())
                .doesNotContain("secret-link");
    }

    @Test
    void sentRowHasNoErrorsAndNoPayloadFlag() {
        NotificationLog sent = log(DeliveryStatus.SENT, null);
        sent.setErrorCode(null);
        sent.setErrorMessage(null);

        DeliveryLogResponse r = DeliveryLogResponse.from(sent);

        assertThat(r.errorCode()).isNull();
        assertThat(r.errorMessage()).isNull();
        assertThat(r.resendable()).isFalse();
    }
}

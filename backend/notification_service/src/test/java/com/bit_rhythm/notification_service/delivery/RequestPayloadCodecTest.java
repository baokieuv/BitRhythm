package com.bit_rhythm.notification_service.delivery;

import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.core.Recipient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestPayloadCodecTest {

    private final RequestPayloadCodec codec = new RequestPayloadCodec(JsonMapper.builder().build());

    private static NotificationRequest request(Map<String, Object> data) {
        return new NotificationRequest("evt-1", NotificationType.PASSWORD_RESET_REQUESTED,
                new Recipient(42L, "john@example.com", "vi"), data, "auth-service");
    }

    @Test
    void roundTripGivesAnEqualRequest() {
        NotificationRequest original = request(Map.of("resetUrl", "https://app/reset?token=abc"));

        assertThat(codec.read(codec.write(original))).isEqualTo(original);
    }

    @Test
    void jsonUsesTheFieldNamesOfTheRecord() {
        String json = codec.write(request(Map.of("k", "v")));

        assertThat(json).contains("\"eventId\":\"evt-1\"")
                .contains("\"type\":\"PASSWORD_RESET_REQUESTED\"")
                .contains("\"userId\":42")
                .contains("\"email\":\"john@example.com\"")
                .contains("\"locale\":\"vi\"")
                .contains("\"source\":\"auth-service\"");
    }

    @Test
    void nestedDataAndNumbersSurvive() {
        NotificationRequest read = codec.read(codec.write(request(
                Map.of("count", 5, "flag", true, "list", List.of("a", "b"), "nested", Map.of("x", "y")))));

        assertThat(read.data()).containsEntry("count", 5).containsEntry("flag", true)
                .containsEntry("list", List.of("a", "b")).containsEntry("nested", Map.of("x", "y"));
    }

    @Test
    void unicodeIsPreserved() {
        NotificationRequest read = codec.read(codec.write(request(Map.of("name", "Nguyễn Văn A 🎵"))));

        assertThat(read.data()).containsEntry("name", "Nguyễn Văn A 🎵");
    }

    @Test
    void nullRecipientFieldsSurvive() {
        NotificationRequest original = new NotificationRequest("evt-2", NotificationType.NEW_FOLLOWER,
                new Recipient(7L, null, null), Map.of(), null);

        NotificationRequest read = codec.read(codec.write(original));

        assertThat(read.recipient().email()).isNull();
        assertThat(read.recipient().locale()).isNull();
        assertThat(read.source()).isNull();
        assertThat(read.data()).isEmpty();
    }

    @Test
    void invalidJsonIsRejected() {
        assertThatThrownBy(() -> codec.read("not json")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void unknownNotificationTypeIsRejected() {
        String json = "{\"eventId\":\"e\",\"type\":\"NO_SUCH_TYPE\",\"recipient\":{\"userId\":1},\"data\":{},\"source\":null}";

        assertThatThrownBy(() -> codec.read(json)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void emptyStringIsRejected() {
        assertThatThrownBy(() -> codec.read("")).isInstanceOf(RuntimeException.class);
    }
}

package com.bit_rhythm.notification_service;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.common.exception.NotificationException;
import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationService;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.delivery.NotificationLog;
import com.bit_rhythm.notification_service.support.TemplateTestSupport;
import com.bit_rhythm.notification_service.template.TemplateRepository;
import com.bit_rhythm.notification_service.template.TemplateService;
import jakarta.persistence.Column;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import static com.bit_rhythm.notification_service.support.TestData.data;
import static com.bit_rhythm.notification_service.support.TestData.recipient;
import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests that describe how the service SHOULD behave but currently does not. They are @Disabled so the build stays
 * green. When you fix an issue, delete its @Disabled line: the test then guards the fix.
 */
class KnownIssuesTest {

    @Test
    void storedErrorMessageFitsTheColumn() throws Exception {
        int columnLength = NotificationLog.class.getDeclaredField("errorMessage").getAnnotation(Column.class).length();
        int truncateTo = (Integer) ReflectionTestUtils.getField(NotificationService.class, "MAX_ERROR_MESSAGE_LENGTH");

        assertThat(truncateTo).isLessThanOrEqualTo(columnLength);
    }

    @Test
    void underscoreLocaleIsUnderstood() {
        TemplateService service = TemplateTestSupport.realService(mock(TemplateRepository.class));

        var content = service.render(request(NotificationType.PASSWORD_CHANGED, recipient(1L, "a@b.com", "vi_VN"), Map.of()), Channel.EMAIL);

        assertThat(content.subject()).isEqualTo("Mật khẩu của bạn đã được thay đổi");
    }

    static Stream<Arguments> everyDefaultChannel() {
        return Arrays.stream(NotificationType.values())
                .flatMap(t -> t.defaultChannels().stream().map(c -> Arguments.of(t, c)));
    }

    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("everyDefaultChannel")
    void everyTypeCanBeRenderedOnEveryDefaultChannelWithTheBundledResources(NotificationType type, Channel channel) {
        TemplateService service = TemplateTestSupport.realService(mock(TemplateRepository.class));
        NotificationRequest request = request(type, recipient(1L, "a@b.com", "en"),
                data("verifyUrl", "https://x/v", "resetUrl", "https://x/r", "actorName", "Alice"));

        var content = service.render(request, channel);

        assertThat(channel == Channel.EMAIL ? content.subject() : content.title()).isNotBlank();
    }
}

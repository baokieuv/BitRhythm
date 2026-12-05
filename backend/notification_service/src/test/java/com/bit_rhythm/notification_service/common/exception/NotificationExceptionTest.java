package com.bit_rhythm.notification_service.common.exception;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;

import java.util.Arrays;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationExceptionTest {

    @Test
    void exposesStatusAndCode() {
        NotificationException e = new NotificationException(HttpStatus.CONFLICT, "ALREADY_SENT", "already delivered");

        assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(e.getCode()).isEqualTo("ALREADY_SENT");
    }

    @Test
    void isARuntimeExceptionSoItPassesThroughTheNotificationPipeline() {
        assertThat(new NotificationException(HttpStatus.BAD_REQUEST, "X", "m")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void errorCodesAreUnique() {
        assertThat(Arrays.stream(NotificationErrorCode.values()).map(NotificationErrorCode::getCode)
                .collect(Collectors.toSet())).hasSize(NotificationErrorCode.values().length);
    }

    @ParameterizedTest
    @EnumSource(NotificationErrorCode.class)
    void everyErrorCodeIsAFailureWithMessageKeyAndStatus(NotificationErrorCode code) {
        assertThat(code.isSuccess()).isFalse();
        assertThat(code.getCode()).startsWith("SMB5");
        assertThat(code.getMessage()).startsWith("error.");
        assertThat(code.getHttpStatus().isError()).isTrue();
    }

    @Test
    void notFoundAndForbiddenMapToTheirHttpStatus() {
        assertThat(NotificationErrorCode.NOTIFICATION_NOT_FOUND.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(NotificationErrorCode.NOTIFICATION_FORBIDDEN_ACCESS.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(NotificationErrorCode.NOTIFICATION_ERROR.getHttpStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}

package com.bit_rhythm.user_service.common;

import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.common.exception.UserException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class UserErrorCodeTest {

    @Test
    void codesAreUnique() {
        Set<String> codes = Arrays.stream(UserErrorCode.values()).map(UserErrorCode::getCode).collect(Collectors.toSet());
        assertThat(codes).hasSize(UserErrorCode.values().length);
    }

    @Test
    void everyErrorIsAFailureWithUserPrefixAndMessageKey() {
        for (UserErrorCode code : UserErrorCode.values()) {
            assertThat(code.isSuccess()).as(code.name()).isFalse();
            assertThat(code.getCode()).as(code.name()).matches("USER\\d{4}");
            assertThat(code.getMessage()).as(code.name()).startsWith("error.");
        }
    }

    @Test
    void httpStatusMapping() {
        assertThat(UserErrorCode.PROFILE_NOT_FOUND.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(UserErrorCode.CANNOT_FOLLOW_SELF.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(UserErrorCode.CANNOT_BLOCK_SELF.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(UserErrorCode.USER_BLOCKED.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(UserErrorCode.AVATAR_TYPE_NOT_ALLOWED.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(UserErrorCode.AVATAR_TOO_LARGE.getHttpStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(UserErrorCode.AVATAR_NOT_UPLOADED.getHttpStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(UserErrorCode.VERIFICATION_NOT_FOUND.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(UserErrorCode.VERIFICATION_ALREADY_PENDING.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(UserErrorCode.ALREADY_VERIFIED.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(UserErrorCode.AUTH_SERVICE_UNAVAILABLE.getHttpStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(UserErrorCode.VERIFICATION_NOT_PENDING.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /**
     * CONFIG CHECK. Every error message key must have a text in messages.properties, otherwise the client gets the raw
     * key ("error.profile_not_found"). In the uploaded project messages.properties only has auth.* keys (copied from
     * auth-service), so this test is expected to FAIL until the keys are added (unless core ships them).
     */
    @Test
    void everyMessageKeyHasATextInMessagesProperties() throws Exception {
        Properties messages = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("messages.properties")) {
            assertThat(in).as("messages.properties on the classpath").isNotNull();
            messages.load(in);
        }
        Set<String> missing = Arrays.stream(UserErrorCode.values())
                .map(UserErrorCode::getMessage)
                .filter(key -> !messages.containsKey(key))
                .collect(Collectors.toSet());
        assertThat(missing).as("message keys without text").isEmpty();
    }

    @Test
    void userException_withoutDetail_messageIsTheKey() {
        UserException e = new UserException(UserErrorCode.PROFILE_NOT_FOUND);
        assertThat(e.getMessage()).isEqualTo("error.profile_not_found");
        assertThat(e.getDetail()).isNull();
    }

    @Test
    void userException_withDetail_appendsDetail() {
        UserException e = new UserException(UserErrorCode.AUTH_SERVICE_UNAVAILABLE, "HTTP 500");
        assertThat(e.getMessage()).isEqualTo("error.auth_service_unavailable: HTTP 500");
        assertThat(e.getDetail()).isEqualTo("HTTP 500");
    }
}

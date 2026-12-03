package com.bit_rhythm.notification_service.common;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CurrentUserTest {

    private static Jwt.Builder jwt() {
        return Jwt.withTokenValue("token").header("alg", "none");
    }

    @Test
    void returnsTheSubjectAsLong() {
        assertThat(CurrentUser.id(jwt().subject("42").build())).isEqualTo(42L);
    }

    @Test
    void supportsIdsBiggerThanInteger() {
        assertThat(CurrentUser.id(jwt().subject("9999999999").build())).isEqualTo(9_999_999_999L);
    }

    @Test
    void missingSubjectIsRejected() {
        Jwt noSubject = jwt().claim("foo", "bar").build();
        assertThatThrownBy(() -> CurrentUser.id(noSubject)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void nonNumericSubjectIsRejected() {
        Jwt service = jwt().subject("auth-service").build();
        assertThatThrownBy(() -> CurrentUser.id(service)).isInstanceOf(NumberFormatException.class);
    }

    @Test
    void blankSubjectIsRejected() {
        Jwt blank = jwt().subject(" ").build();
        assertThatThrownBy(() -> CurrentUser.id(blank)).isInstanceOf(NumberFormatException.class);
    }
}

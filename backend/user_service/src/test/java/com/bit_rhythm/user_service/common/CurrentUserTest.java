package com.bit_rhythm.user_service.common;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CurrentUserTest {

    private static Jwt.Builder base() {
        return Jwt.withTokenValue("t").header("alg", "none").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
    }

    @Test
    void id_numericSubject() {
        assertThat(CurrentUser.id(base().subject("42").build())).isEqualTo(42L);
    }

    @Test
    void id_largeSubject() {
        assertThat(CurrentUser.id(base().subject(String.valueOf(Long.MAX_VALUE)).build())).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void id_nonNumericSubject_throwsNumberFormat() {
        Jwt jwt = base().subject("abc-not-a-number").build();
        assertThatThrownBy(() -> CurrentUser.id(jwt)).isInstanceOf(NumberFormatException.class);
    }

    @Test
    void id_missingSubject_throwsNullPointer() {
        Jwt jwt = base().claim("foo", "bar").build();
        assertThatThrownBy(() -> CurrentUser.id(jwt)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void email_present() {
        assertThat(CurrentUser.email(base().subject("1").claim("email", "ann@example.com").build())).isEqualTo("ann@example.com");
    }

    @Test
    void email_missing_returnsNull() {
        assertThat(CurrentUser.email(base().subject("1").build())).isNull();
    }
}

package com.bit_rhythm.notification_service.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PiiMaskerTest {

    @Nested
    @DisplayName("maskEmail")
    class MaskEmail {

        @ParameterizedTest(name = "{0} -> {1}")
        @CsvSource({
                "john@example.com,        j***@example.com",
                "a@b.com,                 a***@b.com",
                "UPPER@Example.COM,       U***@Example.COM",
                "first.last+tag@mail.io,  f***@mail.io",
                // only the FIRST '@' splits local part / domain
                "a@b@c.com,               a***@b@c.com"
        })
        void keepsFirstCharAndDomain(String input, String expected) {
            assertThat(PiiMasker.maskEmail(input)).isEqualTo(expected);
        }

        @Test
        void nullIsReturnedAsIs() {
            assertThat(PiiMasker.maskEmail(null)).isNull();
        }

        @Test
        void emptyIsReturnedAsIs() {
            assertThat(PiiMasker.maskEmail("")).isEmpty();
        }

        @ParameterizedTest
        @ValueSource(strings = {"no-at-sign", "plainstring", "   "})
        void withoutAtSignEverythingIsHidden(String input) {
            assertThat(PiiMasker.maskEmail(input)).isEqualTo("***");
        }

        @Test
        void atSignInFirstPositionHidesEverything() {
            assertThat(PiiMasker.maskEmail("@example.com")).isEqualTo("***");
        }

        @Test
        void neverLeaksTheLocalPart() {
            assertThat(PiiMasker.maskEmail("secretname@example.com")).doesNotContain("secretname");
        }
    }

    @Nested
    @DisplayName("maskToken")
    class MaskToken {

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"a", "abc", "abcd"})
        void nullEmptyOrUpToFourCharsIsFullyHidden(String token) {
            assertThat(PiiMasker.maskToken(token)).isEqualTo("***");
        }

        @Test
        void fiveCharsKeepsOnlyTheLastFour() {
            assertThat(PiiMasker.maskToken("abcde")).isEqualTo("***bcde");
        }

        @Test
        void longTokenKeepsOnlyTheLastFour() {
            assertThat(PiiMasker.maskToken("eyJhbGciOiJIUzI1NiJ9.payload.sig1234")).isEqualTo("***1234");
        }
    }
}

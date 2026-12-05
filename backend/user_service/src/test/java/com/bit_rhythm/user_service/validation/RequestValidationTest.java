package com.bit_rhythm.user_service.validation;

import com.bit_rhythm.user_service.artist.dto.request.ReviewRequest;
import com.bit_rhythm.user_service.artist.dto.request.SubmitVerificationRequest;
import com.bit_rhythm.user_service.avatar.dto.ConfirmAvatarRequest;
import com.bit_rhythm.user_service.avatar.dto.UploadUrlRequest;
import com.bit_rhythm.user_service.profile.dto.UpdateProfileRequest;
import com.bit_rhythm.user_service.settings.ProfileVisibility;
import com.bit_rhythm.user_service.settings.dto.SettingsRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Bean Validation rules of the request DTOs (what the controllers' @Valid enforces: HTTP 400).
 * Needs a Bean Validation provider on the test classpath (hibernate-validator, see pom suggestions).
 */
class RequestValidationTest {

    static ValidatorFactory factory;
    static Validator validator;

    @BeforeAll
    static void init() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void close() {
        factory.close();
    }

    private static <T> Set<String> invalidFields(T dto) {
        return validator.validate(dto).stream().map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet());
    }

    private static <T> Set<ConstraintViolation<T>> violations(T dto) {
        return validator.validate(dto);
    }

    // ---------------------------------------------------------------- UpdateProfileRequest

    @Nested
    class UpdateProfile {

        @Test
        void validRequest() {
            assertThat(violations(new UpdateProfileRequest("Ann", "bio", "VN"))).isEmpty();
        }

        @Test
        void bioAndCountryAreOptional() {
            assertThat(violations(new UpdateProfileRequest("Ann", null, null))).isEmpty();
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" ", "   ", "\t"})
        void displayNameIsRequiredAndNotBlank(String name) {
            assertThat(invalidFields(new UpdateProfileRequest(name, null, null))).containsExactly("displayName");
        }

        @Test
        void displayName_100IsOk_101IsNot() {
            assertThat(violations(new UpdateProfileRequest("a".repeat(100), null, null))).isEmpty();
            assertThat(invalidFields(new UpdateProfileRequest("a".repeat(101), null, null))).containsExactly("displayName");
        }

        @Test
        void bio_500IsOk_501IsNot() {
            assertThat(violations(new UpdateProfileRequest("Ann", "b".repeat(500), null))).isEmpty();
            assertThat(invalidFields(new UpdateProfileRequest("Ann", "b".repeat(501), null))).containsExactly("bio");
        }

        @ParameterizedTest
        @ValueSource(strings = {"VN", "vn", "Us", "gb"})
        void country_twoLetters_isOk(String code) {
            assertThat(violations(new UpdateProfileRequest("Ann", null, code))).isEmpty();
        }

        @ParameterizedTest
        @ValueSource(strings = {"", " ", "V", "VNM", "V1", "12", "V ", " V", "ß1", "V-"})
        void country_otherShapes_areRejected(String code) {
            assertThat(invalidFields(new UpdateProfileRequest("Ann", null, code))).containsExactly("country");
        }

        @Test
        void severalProblemsAtOnce_areAllReported() {
            assertThat(invalidFields(new UpdateProfileRequest("", "b".repeat(501), "XYZ")))
                    .containsExactlyInAnyOrder("displayName", "bio", "country");
        }
    }

    // ---------------------------------------------------------------- SettingsRequest

    @Nested
    class Settings {

        @ParameterizedTest
        @ValueSource(strings = {"vi", "en"})
        void validLocales(String locale) {
            assertThat(violations(new SettingsRequest(locale, ProfileVisibility.PUBLIC, true))).isEmpty();
        }

        @ParameterizedTest
        @ValueSource(strings = {"fr", "VI", "En", "vi ", " en", "eng", "", "v"})
        void invalidLocales(String locale) {
            assertThat(invalidFields(new SettingsRequest(locale, ProfileVisibility.PUBLIC, true))).containsExactly("locale");
        }

        @Test
        void nullLocale() {
            assertThat(invalidFields(new SettingsRequest(null, ProfileVisibility.PUBLIC, true))).containsExactly("locale");
        }

        @Test
        void nullVisibility() {
            assertThat(invalidFields(new SettingsRequest("en", null, true))).containsExactly("visibility");
        }

        @Test
        void bothVisibilitiesAreOk() {
            assertThat(violations(new SettingsRequest("en", ProfileVisibility.PRIVATE, false))).isEmpty();
            assertThat(violations(new SettingsRequest("vi", ProfileVisibility.PUBLIC, false))).isEmpty();
        }
    }

    // ---------------------------------------------------------------- avatar requests

    @Nested
    class Avatar {

        @Test
        void validUploadUrlRequest() {
            assertThat(violations(new UploadUrlRequest("image/png", 1))).isEmpty();
            assertThat(violations(new UploadUrlRequest("image/png", Long.MAX_VALUE))).isEmpty();
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" ", "\t"})
        void contentTypeRequired(String type) {
            assertThat(invalidFields(new UploadUrlRequest(type, 10))).containsExactly("contentType");
        }

        @ParameterizedTest
        @ValueSource(longs = {0, -1, Long.MIN_VALUE})
        void sizeMustBeAtLeastOne(long size) {
            assertThat(invalidFields(new UploadUrlRequest("image/png", size))).containsExactly("sizeBytes");
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" "})
        void confirmKeyRequired(String key) {
            assertThat(invalidFields(new ConfirmAvatarRequest(key))).containsExactly("key");
        }

        @Test
        void confirmKeyPresent() {
            assertThat(violations(new ConfirmAvatarRequest("avatars/1/a.png"))).isEmpty();
        }
    }

    // ---------------------------------------------------------------- artist requests

    @Nested
    class Artist {

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        void verificationMessageRequired(String message) {
            assertThat(invalidFields(new SubmitVerificationRequest(message))).containsExactly("message");
        }

        @Test
        void verificationMessage_1000IsOk_1001IsNot() {
            assertThat(violations(new SubmitVerificationRequest("m".repeat(1000)))).isEmpty();
            assertThat(invalidFields(new SubmitVerificationRequest("m".repeat(1001)))).containsExactly("message");
        }

        @Test
        void reviewNoteIsOptional_max500() {
            assertThat(violations(new ReviewRequest(null))).isEmpty();
            assertThat(violations(new ReviewRequest(""))).isEmpty();
            assertThat(violations(new ReviewRequest("n".repeat(500)))).isEmpty();
            assertThat(invalidFields(new ReviewRequest("n".repeat(501)))).containsExactly("note");
        }
    }
}

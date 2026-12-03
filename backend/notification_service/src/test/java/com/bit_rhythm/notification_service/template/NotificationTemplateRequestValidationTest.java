package com.bit_rhythm.notification_service.template;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.template.dto.request.NotificationTemplateRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationTemplateRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void start() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void stop() {
        factory.close();
    }

    private static NotificationTemplateRequest valid() {
        return new NotificationTemplateRequest(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", 1, "subject", "<p>body</p>", true);
    }

    private static Set<String> invalidFields(NotificationTemplateRequest request) {
        return validator.validate(request).stream()
                .map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet());
    }

    @Test
    void fullyPopulatedRequestIsValid() {
        assertThat(validator.validate(valid())).isEmpty();
    }

    @Test
    void onlyTheRequiredFieldsAreEnough() {
        NotificationTemplateRequest minimal = new NotificationTemplateRequest(
                NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", null, null, "text", null);
        assertThat(validator.validate(minimal)).isEmpty();
    }

    @Test
    void typeIsRequired() {
        assertThat(invalidFields(new NotificationTemplateRequest(null, Channel.EMAIL, "vi", 1, "s", "b", true)))
                .containsExactly("type");
    }

    @Test
    void channelIsRequired() {
        assertThat(invalidFields(new NotificationTemplateRequest(NotificationType.PASSWORD_CHANGED, null, "vi", 1, "s", "b", true)))
                .containsExactly("channel");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   "})
    void localeIsRequired(String locale) {
        assertThat(invalidFields(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, locale, 1, "s", "b", true))).contains("locale");
    }

    @ParameterizedTest
    @ValueSource(strings = {"vi", "en", "fil", "vi-VN", "en-US", "en_US", "zh-Hant-TW", "VI"})
    void wellFormedLocalesAreAccepted(String locale) {
        assertThat(invalidFields(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, locale, 1, "s", "b", true))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"v", "english", "vi-", "-vi", "vi--VN", "12", "vi VN", "vi-V", "vi_"})
    void malformedLocalesAreRejected(String locale) {
        assertThat(invalidFields(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, locale, 1, "s", "b", true))).containsExactly("locale");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, -100})
    void versionBelowOneIsRejected(int version) {
        assertThat(invalidFields(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", version, "s", "b", true))).containsExactly("version");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, Integer.MAX_VALUE})
    void versionOneOrMoreIsAccepted(int version) {
        assertThat(validator.validate(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", version, "s", "b", true))).isEmpty();
    }

    @Test
    void subjectOf255CharsIsAccepted() {
        assertThat(validator.validate(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", 1, "x".repeat(255), "b", true))).isEmpty();
    }

    @Test
    void subjectOf256CharsIsRejected() {
        assertThat(invalidFields(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", 1, "x".repeat(256), "b", true))).containsExactly("subject");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\n\t "})
    void bodyIsRequiredAndMustNotBeBlank(String body) {
        assertThat(invalidFields(new NotificationTemplateRequest(
                NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", 1, "s", body, true))).containsExactly("body");
    }

    @Test
    void severalProblemsAreAllReported() {
        Set<ConstraintViolation<NotificationTemplateRequest>> violations = validator.validate(
                new NotificationTemplateRequest(null, null, "", 0, "x".repeat(300), " ", null));

        assertThat(violations.stream().map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder("type", "channel", "locale", "version", "subject", "body");
    }
}

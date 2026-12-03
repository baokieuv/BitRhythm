package com.bit_rhythm.notification_service.template;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.common.exception.NotificationException;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.template.dto.request.NotificationTemplateRequest;
import com.bit_rhythm.notification_service.template.dto.response.NotificationTemplateResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationTemplateTest {

    private static NotificationTemplateRequest req(NotificationType type, Channel channel, String locale,
                                                   Integer version, String subject, String body, Boolean active) {
        return new NotificationTemplateRequest(type, channel, locale, version, subject, body, active);
    }

    private static NotificationTemplateRequest req(String locale, Integer version, String subject, String body, Boolean active) {
        return req(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, locale, version, subject, body, active);
    }

    private static NotificationTemplate existing() {
        return new NotificationTemplate(req("en", 2, "subject", "body", true));
    }

    // ------------------------------------------------------------------ creation

    @Test
    void newTemplateDefaultsToVersion1AndActive() {
        NotificationTemplate t = new NotificationTemplate(req("en", null, "s", "b", null));

        assertThat(t.getVersion()).isEqualTo(1);
        assertThat(t.isActive()).isTrue();
        assertThat(t.getType()).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThat(t.getChannel()).isEqualTo(Channel.EMAIL);
        assertThat(t.getSubject()).isEqualTo("s");
        assertThat(t.getBody()).isEqualTo("b");
    }

    @Test
    void newTemplateKeepsExplicitVersionAndInactive() {
        NotificationTemplate t = new NotificationTemplate(req("en", 5, "s", "b", false));

        assertThat(t.getVersion()).isEqualTo(5);
        assertThat(t.isActive()).isFalse();
    }

    @ParameterizedTest(name = "\"{0}\" is stored as \"{1}\"")
    @CsvSource({
            "vi,       vi",
            "VI,       vi",
            "vi-VN,    vi",
            "vi_VN,    vi",
            "EN-us,    en",
            "' en ',   en",
            "zh-Hant-TW, zh",
            "fil,      fil"
    })
    void localeIsReducedToItsLowerCaseLanguage(String input, String stored) {
        assertThat(new NotificationTemplate(req(input, null, "s", "b", null)).getLocale()).isEqualTo(stored);
    }

    @ParameterizedTest
    @CsvSource(value = {"null", "''", "'   '"}, nullValues = "null")
    void blankSubjectIsStoredAsNull(String subject) {
        assertThat(new NotificationTemplate(req("en", null, subject, "b", null)).getSubject()).isNull();
    }

    // ------------------------------------------------------------------ update

    @Test
    void updateChangesSubjectAndBody() {
        NotificationTemplate t = existing();

        t.update(req("en", null, "new subject", "new body", null));

        assertThat(t.getSubject()).isEqualTo("new subject");
        assertThat(t.getBody()).isEqualTo("new body");
    }

    @Test
    void updateWithoutActiveKeepsTheCurrentValue() {
        NotificationTemplate t = existing();
        t.setActive(false);

        t.update(req("en", null, "s", "b", null));

        assertThat(t.isActive()).isFalse();
    }

    @Test
    void updateCanDeactivateAndReactivate() {
        NotificationTemplate t = existing();

        t.update(req("en", null, "s", "b", false));
        assertThat(t.isActive()).isFalse();

        t.update(req("en", null, "s", "b", true));
        assertThat(t.isActive()).isTrue();
    }

    @Test
    void updateWithBlankSubjectClearsIt() {
        NotificationTemplate t = existing();

        t.update(req("en", null, "  ", "b", null));

        assertThat(t.getSubject()).isNull();
    }

    @Test
    void updateMayRepeatTheCurrentVersionOrOmitIt() {
        NotificationTemplate t = existing();   // version 2

        assertThatCode(() -> t.update(req("en", 2, "s", "b", null))).doesNotThrowAnyException();
        assertThatCode(() -> t.update(req("en", null, "s", "b", null))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({"en-US", "EN", "en_GB"})
    void updateAcceptsAnotherSpellingOfTheSameLanguage(String locale) {
        NotificationTemplate t = existing();

        assertThatCode(() -> t.update(req(locale, null, "s", "b", null))).doesNotThrowAnyException();
        assertThat(t.getLocale()).isEqualTo("en");
    }

    @Test
    void updateRefusesAnotherLanguage() {
        assertIdentityChangeRefused(req("vi", null, "s", "b", null));
    }

    @Test
    void updateRefusesAnotherVersion() {
        assertIdentityChangeRefused(req("en", 3, "s", "b", null));
    }

    @Test
    void updateRefusesAnotherType() {
        assertIdentityChangeRefused(req(NotificationType.PASSWORD_RESET_REQUESTED, Channel.EMAIL, "en", null, "s", "b", null));
    }

    @Test
    void updateRefusesAnotherChannel() {
        assertIdentityChangeRefused(req(NotificationType.PASSWORD_CHANGED, Channel.IN_APP, "en", null, "s", "b", null));
    }

    private void assertIdentityChangeRefused(NotificationTemplateRequest request) {
        NotificationTemplate t = existing();

        assertThatThrownBy(() -> t.update(request)).isInstanceOfSatisfying(NotificationException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.getCode()).isEqualTo("TEMPLATE_IDENTITY_CHANGED");
        });
        // nothing was changed by the refused update
        assertThat(t.getSubject()).isEqualTo("subject");
        assertThat(t.getBody()).isEqualTo("body");
        assertThat(t.getLocale()).isEqualTo("en");
        assertThat(t.getVersion()).isEqualTo(2);
    }

    // ------------------------------------------------------------------ lifecycle / response

    @Test
    void touchSetsUpdatedAt() {
        NotificationTemplate t = existing();
        assertThat(t.getUpdatedAt()).isNull();

        t.touch();

        assertThat(t.getUpdatedAt()).isNotNull();
    }

    @Test
    void responseMirrorsTheEntity() {
        NotificationTemplate t = existing();
        t.setId(8L);
        t.touch();

        NotificationTemplateResponse response = NotificationTemplateResponse.from(t);

        assertThat(response.id()).isEqualTo(8L);
        assertThat(response.type()).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThat(response.channel()).isEqualTo(Channel.EMAIL);
        assertThat(response.locale()).isEqualTo("en");
        assertThat(response.version()).isEqualTo(2);
        assertThat(response.subject()).isEqualTo("subject");
        assertThat(response.body()).isEqualTo("body");
        assertThat(response.active()).isTrue();
        assertThat(response.updatedAt()).isEqualTo(t.getUpdatedAt());
    }
}

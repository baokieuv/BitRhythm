package com.bit_rhythm.notification_service.template;

import com.bit_rhythm.core.common.CommonEnums;
import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.channel.RenderedContent;
import com.bit_rhythm.notification_service.common.exception.NotificationException;
import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.template.dto.request.NotificationTemplateRequest;
import com.bit_rhythm.notification_service.template.dto.response.NotificationTemplateResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.NoSuchMessageException;
import org.springframework.http.HttpStatus;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.IContext;
import org.thymeleaf.exceptions.TemplateInputException;
import org.thymeleaf.exceptions.TemplateProcessingException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.bit_rhythm.notification_service.support.TemplateTestSupport.messageSource;
import static com.bit_rhythm.notification_service.support.TemplateTestSupport.template;
import static com.bit_rhythm.notification_service.support.TestData.data;
import static com.bit_rhythm.notification_service.support.TestData.recipient;
import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TemplateServiceTest {

    @Mock TemplateRepository repository;

    TemplateService service;

    @BeforeEach
    void setUp() {
        service = com.bit_rhythm.notification_service.support.TemplateTestSupport.realService(repository);
    }

    // ------------------------------------------------------------------------------------ helpers

    private static NotificationRequest req(NotificationType type, String locale, Map<String, Object> data) {
        return request(type, recipient(42L, "john@example.com", locale), data);
    }

    private void dbTemplateIs(NotificationTemplate template) {
        when(repository.findFirstByTypeAndChannelAndLocaleAndActiveTrueOrderByVersionDesc(any(), any(), any()))
                .thenReturn(Optional.of(template));
    }

    private static void assertNotificationException(Throwable t, HttpStatus status, String code) {
        assertThat(t).isInstanceOfSatisfying(NotificationException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    // =====================================================================================================
    @Nested
    class EmailFromBundledFiles {

        @Test
        void passwordResetInEnglish() {
            RenderedContent c = service.render(
                    req(NotificationType.PASSWORD_RESET_REQUESTED, "en", data("resetUrl", "https://app/reset?token=abc")),
                    Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Reset your password");
            assertThat(c.title()).isNull();
            assertThat(c.body()).contains("Reset your password").contains("https://app/reset?token=abc");
        }

        @Test
        void passwordResetInVietnamese() {
            RenderedContent c = service.render(
                    req(NotificationType.PASSWORD_RESET_REQUESTED, "vi", data("resetUrl", "https://app/reset?token=abc")),
                    Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Đặt lại mật khẩu của bạn");
            assertThat(c.body()).contains("Đặt lại mật khẩu").contains("https://app/reset?token=abc");
        }

        @ParameterizedTest(name = "{0} / {1}")
        @CsvSource({
                "EMAIL_VERIFICATION_REQUESTED, verifyUrl, en",
                "EMAIL_VERIFICATION_REQUESTED, verifyUrl, vi",
                "PASSWORD_RESET_REQUESTED,     resetUrl,  en",
                "PASSWORD_RESET_REQUESTED,     resetUrl,  vi",
                "PASSWORD_CHANGED,             unused,    en",
                "PASSWORD_CHANGED,             unused,    vi"
        })
        void everyBundledEmailTemplateRendersInBothLanguages(NotificationType type, String urlKey, String locale) {
            RenderedContent c = service.render(req(type, locale, data(urlKey, "https://app/link")), Channel.EMAIL);

            assertThat(c.subject()).isNotBlank();
            assertThat(c.body()).contains("<html").contains("</html>");
            if (!"unused".equals(urlKey)) {
                assertThat(c.body()).contains("https://app/link");
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"vi-VN", "VI", "vi-vn"})
        void regionAndCaseOfTheLocaleDoNotMatter(String locale) {
            RenderedContent c = service.render(
                    req(NotificationType.PASSWORD_CHANGED, locale, Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Mật khẩu của bạn đã được thay đổi");
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"  "})
        void missingLocaleFallsBackToEnglish(String locale) {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, locale, Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Your password was changed");
            verify(repository).findFirstByTypeAndChannelAndLocaleAndActiveTrueOrderByVersionDesc(
                    NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en");
        }

        @Test
        void unsupportedLanguageFallsBackToEnglishSubjectAndBody() {
            RenderedContent c = service.render(
                    req(NotificationType.PASSWORD_RESET_REQUESTED, "fr", data("resetUrl", "https://app/r")), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Reset your password");
            assertThat(c.body()).contains("Reset your password");
        }

        @Test
        void thymeleafEscapesHtmlInTheLink() {
            RenderedContent c = service.render(
                    req(NotificationType.PASSWORD_RESET_REQUESTED, "en", data("resetUrl", "https://x/\"><script>alert(1)</script>")),
                    Channel.EMAIL);

            assertThat(c.body()).doesNotContain("<script>alert(1)");
        }

        @Test
        void missingLinkVariableStillRendersButWithoutALink() {
            // current behaviour: bundled templates do not fail on a missing variable (unlike the DB templates)
            RenderedContent c = service.render(req(NotificationType.PASSWORD_RESET_REQUESTED, "en", Map.of()), Channel.EMAIL);

            assertThat(c.body()).doesNotContain("null");
        }

        @Test
        void typeWithoutSubjectMessageFailsWithNoSuchMessage() {
            // ARTIST_VERIFICATION_RESULT has EMAIL as a default channel but no i18n key / template file yet
            assertThatThrownBy(() -> service.render(req(NotificationType.ARTIST_VERIFICATION_RESULT, "en", Map.of()), Channel.EMAIL))
                    .isInstanceOf(NoSuchMessageException.class);
        }
    }

    // =====================================================================================================
    @Nested
    class EmailFromDatabaseTemplate {

        @Test
        void databaseTemplateWinsOverTheBundledFile() {
            dbTemplateIs(template(NotificationType.PASSWORD_RESET_REQUESTED, Channel.EMAIL, "en",
                    "Custom subject", "<p>Custom body</p>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_RESET_REQUESTED, "en", Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Custom subject");
            assertThat(c.body()).isEqualTo("<p>Custom body</p>");
        }

        @Test
        void lookupUsesTypeChannelAndLanguageOnly() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", "s", "b"));

            service.render(req(NotificationType.PASSWORD_CHANGED, "vi-VN", Map.of()), Channel.EMAIL);

            verify(repository).findFirstByTypeAndChannelAndLocaleAndActiveTrueOrderByVersionDesc(
                    NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi");
        }

        @Test
        void placeholdersInSubjectAndBodyAreFilledFromEventData() {
            dbTemplateIs(template(NotificationType.PASSWORD_RESET_REQUESTED, Channel.EMAIL, "en",
                    "Hello {{name}}", "<a href=\"{{url}}\">Reset, {{name}}</a>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_RESET_REQUESTED, "en",
                    data("name", "Tom", "url", "https://x/r")), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Hello Tom");
            assertThat(c.body()).isEqualTo("<a href=\"https://x/r\">Reset, Tom</a>");
        }

        @Test
        void bodyValuesAreHtmlEscapedButSubjectValuesAreNot() {
            dbTemplateIs(template(NotificationType.PASSWORD_RESET_REQUESTED, Channel.EMAIL, "en",
                    "Hi {{name}}", "<p>Hi {{name}}</p>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_RESET_REQUESTED, "en",
                    data("name", "Tom & <Jerry>")), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Hi Tom & <Jerry>");
            assertThat(c.body()).isEqualTo("<p>Hi Tom &amp; &lt;Jerry&gt;</p>");
        }

        @Test
        void scriptInjectionThroughEventDataIsNeutralizedInTheBody() {
            dbTemplateIs(template(NotificationType.PASSWORD_RESET_REQUESTED, Channel.EMAIL, "en", "s", "<p>{{name}}</p>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_RESET_REQUESTED, "en",
                    data("name", "<script>alert('x')</script>")), Channel.EMAIL);

            assertThat(c.body()).doesNotContain("<script>").contains("&lt;script&gt;");
        }

        @Test
        void placeholderMayHaveSpacesAndMayRepeat() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en",
                    "{{ name }} / {{  name  }}", "{{name}}-{{ name }}-{{name}}"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", data("name", "A")), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("A / A");
            assertThat(c.body()).isEqualTo("A-A-A");
        }

        @Test
        void regexSpecialCharactersInValuesAreInsertedLiterally() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "Cost {{price}}", "Cost {{price}}"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en",
                    data("price", "$1.00 \\ $2 ${x}")), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Cost $1.00 \\ $2 ${x}");
            assertThat(c.body()).isEqualTo("Cost $1.00 \\ $2 ${x}");
        }

        @Test
        void nonStringValuesAreConvertedWithToString() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "{{count}} {{flag}}", "{{count}}"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en",
                    data("count", 5, "flag", true)), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("5 true");
        }

        @Test
        void keysMayContainDotsButNestedMapsAreNotNavigated() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "s", "{{user.name}}"));

            RenderedContent flat = service.render(req(NotificationType.PASSWORD_CHANGED, "en",
                    data("user.name", "Bob")), Channel.EMAIL);
            assertThat(flat.body()).isEqualTo("Bob");

            NotificationRequest nested = req(NotificationType.PASSWORD_CHANGED, "en",
                    data("user", Map.of("name", "Bob")));
            assertThatThrownBy(() -> service.render(nested, Channel.EMAIL))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING"));
        }

        @Test
        void textThatLooksLikeAPlaceholderButIsNotStaysUntouched() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en",
                    "{single} {{}} {{ }} {{a b}} {{a-b}}", "{{a-b}} {x}"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("{single} {{}} {{ }} {{a b}} {{a-b}}");
            assertThat(c.body()).isEqualTo("{{a-b}} {x}");
        }

        @Test
        void templateWithoutPlaceholdersIsReturnedAsIs() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "plain", "<p>plain</p>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.EMAIL);

            assertThat(c.body()).isEqualTo("<p>plain</p>");
        }

        @Test
        void missingVariableInBodyFailsWith422() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "s", "<p>{{name}}</p>"));

            assertThatThrownBy(() -> service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.EMAIL))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING"));
        }

        @Test
        void missingVariableInSubjectFailsWith422() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "Hi {{name}}", "<p>ok</p>"));

            assertThatThrownBy(() -> service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.EMAIL))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING"));
        }

        @Test
        void variablePresentWithNullValueCountsAsMissing() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "s", "<p>{{name}}</p>"));

            assertThatThrownBy(() -> service.render(req(NotificationType.PASSWORD_CHANGED, "en", data("name", null)), Channel.EMAIL))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING"));
        }

        @Test
        void emptyStringValueIsNotMissing() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "s", "[{{name}}]"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", data("name", "")), Channel.EMAIL);

            assertThat(c.body()).isEqualTo("[]");
        }

        @Test
        void templateWithoutSubjectUsesTheDefaultMessageSubject() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", null, "<p>db body</p>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Your password was changed");
            assertThat(c.body()).isEqualTo("<p>db body</p>");
        }

        @Test
        void blankSubjectUsesTheDefaultMessageSubjectInTheRecipientsLanguage() {
            dbTemplateIs(template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "vi", "   ", "<p>nội dung</p>"));

            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "vi", Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isEqualTo("Mật khẩu của bạn đã được thay đổi");
        }
    }

    // =====================================================================================================
    @Nested
    class EmailThymeleafFallback {

        TemplateEngine engine;
        TemplateService withMockEngine;

        @BeforeEach
        void initWithMockEngine() {
            // not a field initializer: the outer @Mock repository is only injected right before @BeforeEach
            engine = Mockito.mock(TemplateEngine.class);
            withMockEngine = new TemplateService(engine, repository, messageSource());
        }

        @Test
        void missingFileForTheLanguageFallsBackToTheEnglishFile() {
            when(engine.process(eq("email/password_changed_vi"), any(IContext.class)))
                    .thenThrow(new TemplateInputException("no vi file"));
            when(engine.process(eq("email/password_changed_en"), any(IContext.class))).thenReturn("<html>en</html>");

            RenderedContent c = withMockEngine.render(req(NotificationType.PASSWORD_CHANGED, "vi", Map.of()), Channel.EMAIL);

            assertThat(c.body()).isEqualTo("<html>en</html>");
            assertThat(c.subject()).isEqualTo("Mật khẩu của bạn đã được thay đổi");   // subject stays Vietnamese
        }

        @Test
        void foundFileForTheLanguageIsUsedWithoutTouchingEnglish() {
            when(engine.process(eq("email/password_changed_vi"), any(IContext.class))).thenReturn("<html>vi</html>");

            RenderedContent c = withMockEngine.render(req(NotificationType.PASSWORD_CHANGED, "vi", Map.of()), Channel.EMAIL);

            assertThat(c.body()).isEqualTo("<html>vi</html>");
            verify(engine, never()).process(eq("email/password_changed_en"), any(IContext.class));
        }

        @Test
        void noEnglishFileEitherFailsWithTemplateNotFound() {
            when(engine.process(any(String.class), any(IContext.class))).thenThrow(new TemplateInputException("missing"));

            assertThatThrownBy(() -> withMockEngine.render(req(NotificationType.PASSWORD_CHANGED, "vi", Map.of()), Channel.EMAIL))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.INTERNAL_SERVER_ERROR, "TEMPLATE_NOT_FOUND"));
        }

        @Test
        void errorsInsideAnExistingFileArePropagatedNotHiddenByTheFallback() {
            when(engine.process(eq("email/password_changed_vi"), any(IContext.class)))
                    .thenThrow(new TemplateProcessingException("bad expression"));

            assertThatThrownBy(() -> withMockEngine.render(req(NotificationType.PASSWORD_CHANGED, "vi", Map.of()), Channel.EMAIL))
                    .isInstanceOf(TemplateProcessingException.class);
            verify(engine, never()).process(eq("email/password_changed_en"), any(IContext.class));
        }

        @Test
        void templateModelContainsDataRecipientAndLocale() {
            when(engine.process(any(String.class), any(IContext.class))).thenReturn("<html/>");
            Map<String, Object> data = data("resetUrl", "https://x");
            NotificationRequest request = req(NotificationType.PASSWORD_RESET_REQUESTED, "vi", data);

            withMockEngine.render(request, Channel.EMAIL);

            ArgumentCaptor<IContext> context = ArgumentCaptor.forClass(IContext.class);
            verify(engine).process(eq("email/password_reset_vi"), context.capture());
            assertThat(context.getValue().getVariable("data")).isEqualTo(data);
            assertThat(context.getValue().getVariable("recipient")).isEqualTo(request.recipient());
            assertThat(context.getValue().getLocale()).isEqualTo(Locale.forLanguageTag("vi"));
        }
    }

    // =====================================================================================================
    @Nested
    class InApp {

        @Test
        void newFollowerInEnglishUsesTheActorName() {
            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en", data("actorName", "Alice")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("New follower");
            assertThat(c.body()).isEqualTo("Alice started following you");
            assertThat(c.subject()).isNull();
        }

        @Test
        void newFollowerInVietnamese() {
            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "vi", data("actorName", "Alice")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Người theo dõi mới");
            assertThat(c.body()).isEqualTo("Alice đã bắt đầu theo dõi bạn");
        }

        @Test
        void missingActorNameLeavesAnEmptyArgument() {
            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en", Map.of()), Channel.IN_APP);

            assertThat(c.body()).isEqualTo(" started following you");
        }

        @Test
        void passwordChangedInAppDefaults() {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Password changed");
            assertThat(c.body()).isEqualTo("Your password was changed. If this was not you, reset it immediately.");
        }

        @Test
        void announcementHasADefaultTitleAndAnEmptyBody() {
            RenderedContent c = service.render(req(NotificationType.SYSTEM_ANNOUNCEMENT, "en", Map.of()), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Announcement");
            assertThat(c.body()).isEmpty();
        }

        @Test
        void unsupportedLanguageFallsBackToEnglish() {
            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "fr", data("actorName", "Alice")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("New follower");
        }

        @Test
        void queriesTheTemplateTableForTheInAppChannel() {
            service.render(req(NotificationType.NEW_FOLLOWER, "vi-VN", data("actorName", "A")), Channel.IN_APP);

            verify(repository).findFirstByTypeAndChannelAndLocaleAndActiveTrueOrderByVersionDesc(
                    NotificationType.NEW_FOLLOWER, Channel.IN_APP, "vi");
        }

        // ---- title/body sent inside the event ----

        @Test
        void titleAndBodyFromTheEventWinOverEverything() {
            dbTemplateIs(template(NotificationType.SYSTEM_ANNOUNCEMENT, Channel.IN_APP, "en", "db title", "db body"));

            RenderedContent c = service.render(req(NotificationType.SYSTEM_ANNOUNCEMENT, "en",
                    data("title", "Maintenance", "body", "Tonight at 22:00")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Maintenance");
            assertThat(c.body()).isEqualTo("Tonight at 22:00");
        }

        @Test
        void trackPublishedWorksWhenTheEventCarriesItsOwnText() {
            RenderedContent c = service.render(req(NotificationType.TRACK_PUBLISHED, "en",
                    data("title", "New track", "body", "Artist released 'X'")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("New track");
            assertThat(c.body()).isEqualTo("Artist released 'X'");
        }

        @Test
        void eventTitleAndDefaultBodyCanBeMixed() {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", data("title", "Custom")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Custom");
            assertThat(c.body()).isEqualTo("Your password was changed. If this was not you, reset it immediately.");
        }

        @ParameterizedTest
        @ValueSource(strings = {"", " ", "   "})
        void blankEventTitleIsIgnored(String blank) {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", data("title", blank)), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Password changed");
        }

        @Test
        void nonStringEventTitleIsIgnored() {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", data("title", 123, "body", List.of("x"))),
                    Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Password changed");
            assertThat(c.body()).startsWith("Your password was changed");
        }

        @Test
        void typeWithoutDefaultMessagesAndWithoutEventTextFailsWithNoSuchMessage() {
            // TRACK_PUBLISHED / ARTIST_VERIFICATION_RESULT have no i18n keys yet
            assertThatThrownBy(() -> service.render(req(NotificationType.TRACK_PUBLISHED, "en", Map.of()), Channel.IN_APP))
                    .isInstanceOf(NoSuchMessageException.class);
        }

        // ---- database templates ----

        @Test
        void databaseTemplateSubjectBecomesTheTitleAndBodyIsFilled() {
            dbTemplateIs(template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en",
                    "{{actorName}} follows you", "Say hi to {{actorName}}"));

            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en", data("actorName", "Bob")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("Bob follows you");
            assertThat(c.body()).isEqualTo("Say hi to Bob");
        }

        @Test
        void inAppValuesAreNotHtmlEscapedBecauseTheBodyIsPlainText() {
            dbTemplateIs(template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", "{{actorName}}", "<b>{{actorName}}</b>"));

            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en", data("actorName", "<i>Al</i> & co")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("<i>Al</i> & co");
            assertThat(c.body()).isEqualTo("<b><i>Al</i> & co</b>");
        }

        @Test
        void eventTitleWinsButTheDatabaseBodyIsStillUsed() {
            dbTemplateIs(template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", "db title", "db body {{actorName}}"));

            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en",
                    data("title", "event title", "actorName", "Z")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("event title");
            assertThat(c.body()).isEqualTo("db body Z");
        }

        @Test
        void databaseSubjectIsNotEvaluatedWhenTheEventAlreadyGaveATitle() {
            dbTemplateIs(template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", "{{notInData}}", "ok"));

            assertThatCode(() -> service.render(req(NotificationType.NEW_FOLLOWER, "en", data("title", "T")), Channel.IN_APP))
                    .doesNotThrowAnyException();
        }

        @Test
        void databaseTemplateWithoutSubjectUsesTheDefaultTitle() {
            dbTemplateIs(template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", null, "custom body"));

            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en", data("actorName", "A")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("New follower");
            assertThat(c.body()).isEqualTo("custom body");
        }

        @Test
        void blankDatabaseBodyUsesTheDefaultBody() {
            NotificationTemplate t = template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", "custom title", "x");
            t.setBody("   ");
            dbTemplateIs(t);

            RenderedContent c = service.render(req(NotificationType.NEW_FOLLOWER, "en", data("actorName", "A")), Channel.IN_APP);

            assertThat(c.title()).isEqualTo("custom title");
            assertThat(c.body()).isEqualTo("A started following you");
        }

        @Test
        void missingVariableInADatabaseTemplateFailsWith422() {
            dbTemplateIs(template(NotificationType.NEW_FOLLOWER, Channel.IN_APP, "en", "t", "{{missing}}"));

            assertThatThrownBy(() -> service.render(req(NotificationType.NEW_FOLLOWER, "en", Map.of()), Channel.IN_APP))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING"));
        }
    }

    // =====================================================================================================
    @Nested
    class Dispatch {

        @Test
        void emailChannelProducesSubjectAndHtml() {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.EMAIL);

            assertThat(c.subject()).isNotNull();
            assertThat(c.title()).isNull();
        }

        @Test
        void inAppChannelProducesTitleAndPlainBody() {
            RenderedContent c = service.render(req(NotificationType.PASSWORD_CHANGED, "en", Map.of()), Channel.IN_APP);

            assertThat(c.title()).isNotNull();
            assertThat(c.subject()).isNull();
        }
    }

    // =====================================================================================================
    @Nested
    class AdminCrud {

        private NotificationTemplateRequest createRequest(String locale, Integer version, String subject, Boolean active) {
            return new NotificationTemplateRequest(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, locale, version,
                    subject, "<p>body</p>", active);
        }

        private NotificationTemplate stored(Long id) {
            NotificationTemplate t = template(NotificationType.PASSWORD_CHANGED, Channel.EMAIL, "en", "old subject", "old body");
            t.setId(id);
            return t;
        }

        @Test
        void listReturnsOnlyNonDeletedTemplatesAsResponses() {
            NotificationTemplate a = stored(1L);
            NotificationTemplate b = stored(2L);
            when(repository.findAllByIsDeleted(CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(List.of(a, b));

            List<NotificationTemplateResponse> result = service.listTemplates();

            assertThat(result).extracting(NotificationTemplateResponse::id).containsExactly(1L, 2L);
            assertThat(result.get(0).subject()).isEqualTo("old subject");
        }

        @Test
        void listOfNothingIsEmpty() {
            when(repository.findAllByIsDeleted(CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(List.of());

            assertThat(service.listTemplates()).isEmpty();
        }

        @Test
        void createSavesANormalizedTemplateAndReturnsIt() {
            NotificationTemplateResponse response = service.create(createRequest("vi-VN", null, "  ", null));

            ArgumentCaptor<NotificationTemplate> saved = ArgumentCaptor.forClass(NotificationTemplate.class);
            verify(repository).save(saved.capture());
            assertThat(saved.getValue().getLocale()).isEqualTo("vi");
            assertThat(saved.getValue().getVersion()).isEqualTo(1);
            assertThat(saved.getValue().isActive()).isTrue();
            assertThat(saved.getValue().getSubject()).isNull();

            assertThat(response.locale()).isEqualTo("vi");
            assertThat(response.version()).isEqualTo(1);
            assertThat(response.active()).isTrue();
            assertThat(response.body()).isEqualTo("<p>body</p>");
            assertThat(response.type()).isEqualTo(NotificationType.PASSWORD_CHANGED);
            assertThat(response.channel()).isEqualTo(Channel.EMAIL);
        }

        @Test
        void createKeepsAnExplicitVersionAndInactiveFlag() {
            NotificationTemplateResponse response = service.create(createRequest("en", 7, "subj", false));

            assertThat(response.version()).isEqualTo(7);
            assertThat(response.active()).isFalse();
            assertThat(response.subject()).isEqualTo("subj");
        }

        @Test
        void updateChangesSubjectBodyAndActive() {
            NotificationTemplate t = stored(3L);
            when(repository.findById(3L)).thenReturn(Optional.of(t));

            NotificationTemplateResponse response = service.update(3L, createRequest("en", null, "new subject", false));

            verify(repository).save(t);
            assertThat(response.subject()).isEqualTo("new subject");
            assertThat(response.body()).isEqualTo("<p>body</p>");
            assertThat(response.active()).isFalse();
            assertThat(response.id()).isEqualTo(3L);
        }

        @Test
        void updateOfAnUnknownTemplateFailsWith404() {
            when(repository.findById(99L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.update(99L, createRequest("en", null, "s", null)))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.NOT_FOUND, "TEMPLATE_NOT_FOUND"));
            verify(repository, never()).save(any(NotificationTemplate.class));
        }

        @Test
        void updateThatChangesTheIdentityIsRefusedAndNothingIsSaved() {
            NotificationTemplate t = stored(3L);
            when(repository.findById(3L)).thenReturn(Optional.of(t));

            assertThatThrownBy(() -> service.update(3L, createRequest("vi", null, "s", null)))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.BAD_REQUEST, "TEMPLATE_IDENTITY_CHANGED"));
            verify(repository, never()).save(any(NotificationTemplate.class));
            assertThat(t.getBody()).isEqualTo("old body");
        }

        @Test
        void deleteIsASoftDelete() {
            NotificationTemplate t = stored(4L);
            when(repository.findById(4L)).thenReturn(Optional.of(t));

            service.delete(4L);

            verify(repository).save(t);
            verify(repository, never()).delete(any(NotificationTemplate.class));
            verify(repository, never()).deleteById(any());
            assertThat(t.getIsDeleted()).isEqualTo(CommonEnums.DeletedStatus.DELETED.getCode());
        }

        @Test
        void deleteOfAnUnknownTemplateFailsWith404() {
            when(repository.findById(99L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.delete(99L))
                    .satisfies(e -> assertNotificationException(e, HttpStatus.NOT_FOUND, "TEMPLATE_NOT_FOUND"));
            verify(repository, never()).save(any(NotificationTemplate.class));
        }
    }
}

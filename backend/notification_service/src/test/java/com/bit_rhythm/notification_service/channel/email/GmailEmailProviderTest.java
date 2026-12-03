package com.bit_rhythm.notification_service.channel.email;

import com.bit_rhythm.notification_service.common.exception.NotificationException;
import com.bit_rhythm.notification_service.config.NotificationProperties;
import jakarta.mail.Message;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GmailEmailProviderTest {

    private static NotificationProperties properties(NotificationProperties.Gmail gmail) {
        return new NotificationProperties(null,
                new NotificationProperties.Email("gmail", "ignored@x.com", "Bit Rhythm", gmail),
                null, null, null, null);
    }

    private static GmailEmailProvider provider(String username, String appPassword) {
        return new GmailEmailProvider(properties(new NotificationProperties.Gmail(username, appPassword, 500)));
    }

    private static JavaMailSenderImpl internalSender(GmailEmailProvider provider) {
        return (JavaMailSenderImpl) ReflectionTestUtils.getField(provider, "mailSender");
    }

    // =====================================================================================================
    @Nested
    class Construction {

        @Test
        void nameIsGmail() {
            assertThat(provider("me@gmail.com", "abcdefghijklmnop").name()).isEqualTo("gmail");
        }

        @Test
        void missingGmailSectionIsRejectedWithAHelpfulMessage() {
            assertThatThrownBy(() -> new GmailEmailProvider(properties(null)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("GMAIL_USERNAME").hasMessageContaining("GMAIL_APP_PASSWORD");
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"  ", "\t"})
        void blankUsernameIsRejected(String username) {
            assertThatThrownBy(() -> provider(username, "abcdefghijklmnop")).isInstanceOf(IllegalStateException.class);
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"  ", "\t"})
        void blankAppPasswordIsRejected(String password) {
            assertThatThrownBy(() -> provider("me@gmail.com", password)).isInstanceOf(IllegalStateException.class);
        }

        @Test
        void connectsToGmailSubmissionPortWithTheAccountCredentials() {
            JavaMailSenderImpl sender = internalSender(provider("  me@gmail.com  ", "abcdefghijklmnop"));

            assertThat(sender.getHost()).isEqualTo("smtp.gmail.com");
            assertThat(sender.getPort()).isEqualTo(587);
            assertThat(sender.getUsername()).isEqualTo("me@gmail.com");          // trimmed
            assertThat(sender.getDefaultEncoding()).isEqualTo("UTF-8");
        }

        @Test
        void spacesInTheDisplayedAppPasswordAreRemoved() {
            JavaMailSenderImpl sender = internalSender(provider("me@gmail.com", "abcd efgh ijkl mnop"));

            assertThat(sender.getPassword()).isEqualTo("abcdefghijklmnop");
        }

        @Test
        void smtpPropertiesRequireAuthAndStartTls() {
            Properties smtp = internalSender(provider("me@gmail.com", "abcdefghijklmnop")).getJavaMailProperties();

            assertThat(smtp.get("mail.transport.protocol")).isEqualTo("smtp");
            assertThat(smtp.get("mail.smtp.auth")).isEqualTo("true");
            assertThat(smtp.get("mail.smtp.starttls.enable")).isEqualTo("true");
            assertThat(smtp.get("mail.smtp.starttls.required")).isEqualTo("true");
            assertThat(smtp.get("mail.smtp.connectiontimeout")).isEqualTo("5000");
            assertThat(smtp.get("mail.smtp.timeout")).isEqualTo("10000");
            assertThat(smtp.get("mail.smtp.writetimeout")).isEqualTo("10000");
        }
    }

    // =====================================================================================================
    @Nested
    class Sending {

        final GmailEmailProvider provider = provider("me@gmail.com", "abcdefghijklmnop");
        final JavaMailSenderImpl sender = mock(JavaMailSenderImpl.class);
        final MimeMessage mime = new JavaMailSenderImpl().createMimeMessage();

        {
            when(sender.createMimeMessage()).thenReturn(mime);
            ReflectionTestUtils.setField(provider, "mailSender", sender);   // do not talk to the real Gmail
        }

        @Test
        void sendsFromTheGmailAccountWithTheConfiguredDisplayName() throws Exception {
            provider.send(new EmailMessage("john@example.com", "Hello", "<p>Hi</p>"));

            verify(sender).send(mime);
            InternetAddress from = (InternetAddress) mime.getFrom()[0];
            InternetAddress to = (InternetAddress) mime.getRecipients(Message.RecipientType.TO)[0];
            assertThat(from.getAddress()).isEqualTo("me@gmail.com");
            assertThat(from.getPersonal()).isEqualTo("Bit Rhythm");
            assertThat(to.getAddress()).isEqualTo("john@example.com");
            assertThat(mime.getSubject()).isEqualTo("Hello");
            assertThat(mime.getContent()).isEqualTo("<p>Hi</p>");
            assertThat(mime.getDataHandler().getContentType()).contains("text/html");
        }

        @Test
        void returnsTheMessageIdAssignedByTheTransport() {
            doAnswer(inv -> {
                mime.setHeader("Message-ID", "<abc123@mail.gmail.com>");
                return null;
            }).when(sender).send(any(MimeMessage.class));

            assertThat(provider.send(new EmailMessage("a@b.com", "s", "b"))).isEqualTo("<abc123@mail.gmail.com>");
        }

        @Test
        void fallsBackToARandomUuidWhenNoMessageIdWasAssigned() {
            String id = provider.send(new EmailMessage("a@b.com", "s", "b"));

            assertThat(UUID.fromString(id)).isNotNull();
        }

        @Test
        void rejectedCredentialsAreANotificationExceptionSoKafkaDoesNotRetry() {
            doThrow(new MailAuthenticationException("535 bad credentials")).when(sender).send(any(MimeMessage.class));

            assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", "s", "b")))
                    .isInstanceOfSatisfying(NotificationException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
                        assertThat(e.getCode()).isEqualTo("GMAIL_AUTH_FAILED");
                    });
        }

        @Test
        void networkFailureIsARetryableIllegalStateException() {
            MailSendException cause = new MailSendException("timeout");
            doThrow(cause).when(sender).send(any(MimeMessage.class));

            assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", "s", "b")))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(NotificationException.class)
                    .hasMessage("Gmail send failed")
                    .hasCause(cause);
        }

        @Test
        void invalidMessageFailsBeforeSending() {
            assertThatThrownBy(() -> provider.send(new EmailMessage(null, "s", "b"))).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", null, "b"))).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", "s", null))).isInstanceOf(IllegalStateException.class);
            verify(sender, never()).send(any(MimeMessage.class));
        }
    }
}

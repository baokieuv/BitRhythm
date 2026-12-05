package com.bit_rhythm.notification_service.channel.email;

import com.bit_rhythm.notification_service.config.NotificationProperties;
import jakarta.mail.Message;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SmtpEmailProviderTest {

    @Mock JavaMailSender mailSender;

    MimeMessage mime;
    SmtpEmailProvider provider;

    @BeforeEach
    void setUp() {
        mime = new JavaMailSenderImpl().createMimeMessage();   // a real, empty MimeMessage (no connection is made)
        when(mailSender.createMimeMessage()).thenReturn(mime);
        NotificationProperties properties = new NotificationProperties(null,
                new NotificationProperties.Email("smtp", "no-reply@bitrhythm.local", "Bit Rhythm", null),
                null, null, null, null);
        provider = new SmtpEmailProvider(mailSender, properties);
    }

    @Test
    void nameIsSmtp() {
        assertThat(provider.name()).isEqualTo("smtp");
    }

    @Test
    void buildsAndSendsAnHtmlMessageFromTheConfiguredSender() throws Exception {
        provider.send(new EmailMessage("john@example.com", "Hello", "<p>Hi</p>"));

        verify(mailSender).send(mime);
        InternetAddress from = (InternetAddress) mime.getFrom()[0];
        InternetAddress to = (InternetAddress) mime.getRecipients(Message.RecipientType.TO)[0];
        assertThat(from.getAddress()).isEqualTo("no-reply@bitrhythm.local");
        assertThat(from.getPersonal()).isEqualTo("Bit Rhythm");
        assertThat(to.getAddress()).isEqualTo("john@example.com");
        assertThat(mime.getRecipients(Message.RecipientType.TO)).hasSize(1);
        assertThat(mime.getSubject()).isEqualTo("Hello");
        assertThat(mime.getContent()).isEqualTo("<p>Hi</p>");
        assertThat(mime.getDataHandler().getContentType()).contains("text/html");
    }

    @Test
    void unicodeSubjectAndBodySurvive() throws Exception {
        provider.send(new EmailMessage("john@example.com", "Đặt lại mật khẩu", "<p>Xin chào</p>"));

        assertThat(mime.getSubject()).isEqualTo("Đặt lại mật khẩu");
        assertThat(mime.getContent()).isEqualTo("<p>Xin chào</p>");
    }

    @Test
    void returnsAFreshUuidAsMessageIdBecauseSmtpGivesNone() {
        String first = provider.send(new EmailMessage("a@b.com", "s", "b"));

        assertThat(UUID.fromString(first)).isNotNull();
    }

    @Test
    void transportFailureBecomesARetryableIllegalStateException() {
        MailSendException cause = new MailSendException("connection refused");
        doThrow(cause).when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", "s", "b")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("SMTP send failed")
                .hasCause(cause);
    }

    @Test
    void missingRecipientFailsBeforeSending() {
        assertThatThrownBy(() -> provider.send(new EmailMessage(null, "s", "b")))
                .isInstanceOf(IllegalStateException.class).hasMessage("SMTP send failed");
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void malformedRecipientFailsBeforeSending() {
        assertThatThrownBy(() -> provider.send(new EmailMessage("", "s", "b")))
                .isInstanceOf(IllegalStateException.class);
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void missingSubjectFailsBeforeSending() {
        assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", null, "b")))
                .isInstanceOf(IllegalStateException.class);
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    void missingBodyFailsBeforeSending() {
        assertThatThrownBy(() -> provider.send(new EmailMessage("a@b.com", "s", null)))
                .isInstanceOf(IllegalStateException.class);
        verify(mailSender, never()).send(any(MimeMessage.class));
    }
}

package com.bit_rhythm.notification_service.channel.email;

import com.bit_rhythm.notification_service.config.NotificationProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.javamail.JavaMailSender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** notification.email.provider decides which EmailProvider bean exists. */
class EmailProviderSelectionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(SmtpEmailProvider.class, GmailEmailProvider.class, EmailChannelSender.class)
            .withBean(JavaMailSender.class, () -> mock(JavaMailSender.class))
            .withBean(NotificationProperties.class, () -> new NotificationProperties(null,
                    new NotificationProperties.Email("x", "no-reply@x.com", "Bit Rhythm",
                            new NotificationProperties.Gmail("me@gmail.com", "abcdefghijklmnop", 500)),
                    null, null, null, null));

    @Test
    void smtpIsTheDefaultWhenNothingIsConfigured() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(SmtpEmailProvider.class);
            assertThat(context).doesNotHaveBean(GmailEmailProvider.class);
            assertThat(context).hasSingleBean(EmailProvider.class);
        });
    }

    @Test
    void smtpWhenExplicitlySelected() {
        runner.withPropertyValues("notification.email.provider=smtp").run(context -> {
            assertThat(context).hasSingleBean(SmtpEmailProvider.class);
            assertThat(context).doesNotHaveBean(GmailEmailProvider.class);
        });
    }

    @Test
    void gmailWhenSelected() {
        runner.withPropertyValues("notification.email.provider=gmail").run(context -> {
            assertThat(context).hasSingleBean(GmailEmailProvider.class);
            assertThat(context).doesNotHaveBean(SmtpEmailProvider.class);
            assertThat(context.getBean(EmailChannelSender.class)).isNotNull();
        });
    }

    @Test
    void unknownProviderLeavesNoEmailProviderSoStartupFailsFast() {
        runner.withPropertyValues("notification.email.provider=ses").run(context -> {
            assertThat(context).hasFailed();   // EmailChannelSender has no EmailProvider to depend on
        });
    }

    @Test
    void gmailWithoutCredentialsFailsStartupInsteadOfFailingEveryEmail() {
        new ApplicationContextRunner()
                .withUserConfiguration(GmailEmailProvider.class)
                .withBean(NotificationProperties.class, () -> new NotificationProperties(null,
                        new NotificationProperties.Email("gmail", "x@x.com", "Bit Rhythm",
                                new NotificationProperties.Gmail("change-me", " ", 500)),
                        null, null, null, null))
                .withPropertyValues("notification.email.provider=gmail")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
                });
    }
}

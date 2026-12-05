package com.bit_rhythm.notification_service.support;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.template.NotificationTemplate;
import com.bit_rhythm.notification_service.template.TemplateRepository;
import com.bit_rhythm.notification_service.template.TemplateService;
import com.bit_rhythm.notification_service.template.dto.request.NotificationTemplateRequest;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.nio.charset.StandardCharsets;

/** Real message bundles + real Thymeleaf templates from src/main/resources, same settings as application.yaml. */
public final class TemplateTestSupport {

    private TemplateTestSupport() {
    }

    public static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");              // spring.messages.basename
        source.setFallbackToSystemLocale(false);          // spring.messages.fallback-to-system-locale
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        return source;
    }

    public static SpringTemplateEngine thymeleaf() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding(StandardCharsets.UTF_8.name());
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine;
    }

    public static TemplateService realService(TemplateRepository repository) {
        return new TemplateService(thymeleaf(), repository, messageSource());
    }

    public static NotificationTemplate template(NotificationType type, Channel channel, String locale,
                                                String subject, String body) {
        return new NotificationTemplate(
                new NotificationTemplateRequest(type, channel, locale, null, subject, body, null));
    }
}
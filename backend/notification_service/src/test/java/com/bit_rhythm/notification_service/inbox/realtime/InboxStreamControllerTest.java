package com.bit_rhythm.notification_service.inbox.realtime;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InboxStreamControllerTest {

    private final SseEmitterRegistry registry = mock(SseEmitterRegistry.class);
    private final InboxStreamController controller = new InboxStreamController(registry);

    @Test
    void registersTheConnectionForTheUserInTheToken() {
        SseEmitter emitter = new SseEmitter();
        when(registry.register(42L)).thenReturn(emitter);

        SseEmitter result = controller.stream(Jwt.withTokenValue("t").header("alg", "none").subject("42").build());

        assertThat(result).isSameAs(emitter);
        verify(registry).register(42L);
    }

    @Test
    void tokenWithoutANumericSubjectOpensNoConnection() {
        Jwt service = Jwt.withTokenValue("t").header("alg", "none").subject("auth-service").build();

        assertThatThrownBy(() -> controller.stream(service)).isInstanceOf(NumberFormatException.class);
        verifyNoInteractions(registry);
    }
}

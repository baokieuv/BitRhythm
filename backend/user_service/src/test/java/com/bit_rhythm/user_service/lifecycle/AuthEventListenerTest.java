package com.bit_rhythm.user_service.lifecycle;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class AuthEventListenerTest {

    @Mock AccountLifecycleService lifecycleService;
    AuthEventListener listener;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = JsonMapper.builder().build();
        listener = new AuthEventListener(lifecycleService, mapper);
    }

    @Test
    void validEvent_isPassedToTheLifecycleService() {
        listener.onEvent("""
                {"eventId":"user-registered:42","eventType":"USER_REGISTERED","version":1,
                 "occurredAt":"2026-11-08T10:15:30Z","userId":42,"email":"ann@example.com","username":"ann"}""");

        ArgumentCaptor<AuthEvent> c = ArgumentCaptor.forClass(AuthEvent.class);
        verify(lifecycleService).handle(c.capture());
        AuthEvent e = c.getValue();
        assertThat(e.eventId()).isEqualTo("user-registered:42");
        assertThat(e.eventType()).isEqualTo("USER_REGISTERED");
        assertThat(e.userId()).isEqualTo(42L);
        assertThat(e.email()).isEqualTo("ann@example.com");
        assertThat(e.username()).isEqualTo("ann");
        assertThat(e.occurredAt()).isEqualTo(Instant.parse("2026-11-08T10:15:30Z"));
    }

    @Test
    void unknownFieldsAreIgnored_soAuthServiceCanAddFields() {
        listener.onEvent("{\"eventId\":\"e1\",\"eventType\":\"USER_DELETED\",\"userId\":7,\"brandNewField\":{\"x\":1}}");
        verify(lifecycleService).handle(any(AuthEvent.class));
    }

    @Test
    void emailAndUsernameAreOptional_forDeletedAndDisabled() {
        listener.onEvent("{\"eventId\":\"e1\",\"eventType\":\"USER_DISABLED\",\"userId\":7}");

        ArgumentCaptor<AuthEvent> c = ArgumentCaptor.forClass(AuthEvent.class);
        verify(lifecycleService).handle(c.capture());
        assertThat(c.getValue().email()).isNull();
        assertThat(c.getValue().username()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{", "", "[1,2,3]", "\"just a string\"", "{\"userId\":\"abc\",\"eventId\":\"e\",\"eventType\":\"USER_DELETED\"}"})
    void malformedPayload_isLoggedAndDropped_noExceptionSoKafkaDoesNotRetryForever(String json) {
        listener.onEvent(json);
        verifyNoInteractions(lifecycleService);
    }

    @Test
    void nullPayload_isDropped() {
        listener.onEvent(null);
        verifyNoInteractions(lifecycleService);
    }

    @Test
    void jsonNullLiteral_isDropped() {
        listener.onEvent("null");
        verifyNoInteractions(lifecycleService);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"eventType\":\"USER_DELETED\",\"userId\":1}",                       // no eventId
            "{\"eventId\":\"\",\"eventType\":\"USER_DELETED\",\"userId\":1}",      // blank eventId
            "{\"eventId\":\"  \",\"eventType\":\"USER_DELETED\",\"userId\":1}",
            "{\"eventId\":\"e1\",\"userId\":1}",                                   // no eventType
            "{\"eventId\":\"e1\",\"eventType\":\" \",\"userId\":1}",               // blank eventType
            "{\"eventId\":\"e1\",\"eventType\":\"USER_DELETED\"}",                 // no userId
            "{\"eventId\":\"e1\",\"eventType\":\"USER_DELETED\",\"userId\":null}"
    })
    void missingRequiredFields_areDropped(String json) {
        listener.onEvent(json);
        verifyNoInteractions(lifecycleService);
    }

    @Test
    void businessFailureInTheService_propagates_soTheKafkaErrorHandlerCanRetry() {
        doThrow(new IllegalStateException("db down")).when(lifecycleService).handle(any(AuthEvent.class));

        assertThatThrownBy(() -> listener.onEvent("{\"eventId\":\"e1\",\"eventType\":\"USER_DELETED\",\"userId\":1}"))
                .isInstanceOf(IllegalStateException.class);
    }
}

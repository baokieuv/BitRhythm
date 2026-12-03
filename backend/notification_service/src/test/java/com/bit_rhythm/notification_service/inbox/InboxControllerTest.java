package com.bit_rhythm.notification_service.inbox;

import com.bit_rhythm.core.dto.ApiResponseFormat;
import com.bit_rhythm.core.exception.CoreErrorCode;
import com.bit_rhythm.core.utils.ResponseFactory;
import com.bit_rhythm.notification_service.core.NotificationType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InboxControllerTest {

    @Mock InboxService inboxService;
    @Mock ResponseFactory responseFactory;

    InboxController controller;
    final Jwt user42 = Jwt.withTokenValue("t").header("alg", "none").subject("42").build();
    final ResponseEntity<ApiResponseFormat<Object>> ok = ResponseEntity.ok().build();

    @BeforeEach
    void setUp() {
        controller = new InboxController(inboxService, responseFactory);
        doReturn(ok).when(responseFactory).response(any(), Optional.ofNullable(any()));
    }

    private Object responseData() {
        ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
        verify(responseFactory).response(eq(CoreErrorCode.SUCCESS), data.capture());
        return data.getValue();
    }

    @Test
    void listUsesTheUserIdFromTheTokenAndWrapsTheItemsInASuccessResponse() {
        List<InboxResponse> items = List.of(new InboxResponse(9L, NotificationType.NEW_FOLLOWER, "t", "b", null, Instant.now()));
        when(inboxService.list(42L, 100L, 10, true)).thenReturn(items);

        ResponseEntity<ApiResponseFormat<Object>> result = controller.list(user42, 100L, 10, true);

        assertThat(result).isSameAs(ok);
        assertThat(responseData()).isEqualTo(items);
    }

    @Test
    void listWithoutCursorPassesNull() {
        when(inboxService.list(42L, null, 20, false)).thenReturn(List.of());

        controller.list(user42, null, 20, false);

        verify(inboxService).list(42L, null, 20, false);
        assertThat(responseData()).isEqualTo(List.of());
    }

    @Test
    void unreadCountIsReturnedAsCountField() {
        when(inboxService.unreadCount(42L)).thenReturn(3L);

        controller.unreadCount(user42);

        assertThat(responseData()).isEqualTo(Map.of("count", 3L));
    }

    @Test
    void markReadDelegatesAndReturnsSuccessWithoutData() {
        ResponseEntity<ApiResponseFormat<Object>> result = controller.markRead(user42, 7L);

        verify(inboxService).markRead(42L, 7L);
        assertThat(result).isSameAs(ok);
        assertThat(responseData()).isNull();
    }

    @Test
    void markAllReadDelegatesAndReturnsSuccessWithoutData() {
        controller.markAllRead(user42);

        verify(inboxService).markAllRead(42L);
        assertThat(responseData()).isNull();
    }

    @Test
    void deleteDelegatesAndReturnsSuccessWithoutData() {
        controller.delete(user42, 7L);

        verify(inboxService).delete(42L, 7L);
        assertThat(responseData()).isNull();
    }

    @Test
    void aTokenWithoutANumericSubjectNeverReachesTheService() {
        Jwt serviceToken = Jwt.withTokenValue("t").header("alg", "none").subject("auth-service").build();

        assertThatThrownBy(() -> controller.list(serviceToken, null, 20, false)).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> controller.unreadCount(serviceToken)).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> controller.markRead(serviceToken, 1L)).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> controller.markAllRead(serviceToken)).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> controller.delete(serviceToken, 1L)).isInstanceOf(NumberFormatException.class);
        verifyNoInteractions(inboxService);
    }
}

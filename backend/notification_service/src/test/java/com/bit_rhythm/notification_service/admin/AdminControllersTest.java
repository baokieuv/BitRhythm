package com.bit_rhythm.notification_service.admin;

import com.bit_rhythm.core.dto.ApiResponseFormat;
import com.bit_rhythm.core.exception.CoreErrorCode;
import com.bit_rhythm.core.utils.ResponseFactory;
import com.bit_rhythm.notification_service.delivery.DeliveryStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminControllersTest {

    @Mock AdminDeliveryService deliveryService;
    @Mock DlqReplayService dlqReplayService;
    @Mock ResponseFactory responseFactory;

    final ResponseEntity<ApiResponseFormat<Object>> ok = ResponseEntity.ok().build();

    @BeforeEach
    void setUp() {
        doReturn(ok).when(responseFactory).response(any(), Optional.ofNullable(any()));
    }

    private Object responseData() {
        ArgumentCaptor<Object> data = ArgumentCaptor.forClass(Object.class);
        verify(responseFactory).response(eq(CoreErrorCode.SUCCESS), data.capture());
        return data.getValue();
    }

    // ------------------------------------------------------------------ delivery logs

    @Test
    void logSearchPassesFiltersAndPagingToTheService() {
        AdminDeliveryController controller = new AdminDeliveryController(deliveryService, responseFactory);
        when(deliveryService.search(DeliveryStatus.FAILED, 42L, 2, 50)).thenReturn(org.springframework.data.domain.Page.empty());

        assertThat(controller.search(DeliveryStatus.FAILED, 42L, 2, 50)).isSameAs(ok);

        verify(deliveryService).search(DeliveryStatus.FAILED, 42L, 2, 50);
        assertThat(responseData()).isEqualTo(org.springframework.data.domain.Page.empty());
    }

    @Test
    void logSearchWithoutFiltersPassesNulls() {
        AdminDeliveryController controller = new AdminDeliveryController(deliveryService, responseFactory);

        controller.search(null, null, 0, 20);

        verify(deliveryService).search(null, null, 0, 20);
    }

    @Test
    void resendDelegatesWithTheLogId() {
        AdminDeliveryController controller = new AdminDeliveryController(deliveryService, responseFactory);

        controller.resend(5L);

        verify(deliveryService).resend(5L);
    }

    // ------------------------------------------------------------------ dlq

    @Test
    void dlqReplayUsesTheRequestedMaxAndReportsTheCount() {
        AdminDlqController controller = new AdminDlqController(dlqReplayService);
        when(dlqReplayService.replay(100)).thenReturn(7);

        assertThat(controller.replay(100)).isEqualTo(Map.of("replayed", 7));
    }

    @Test
    void dlqReplayIsCappedAt1000() {
        AdminDlqController controller = new AdminDlqController(dlqReplayService);
        when(dlqReplayService.replay(1000)).thenReturn(1000);

        assertThat(controller.replay(5000)).isEqualTo(Map.of("replayed", 1000));
        verify(dlqReplayService).replay(1000);
    }

    @Test
    void dlqReplayOfExactly1000IsNotChanged() {
        AdminDlqController controller = new AdminDlqController(dlqReplayService);

        controller.replay(1000);

        verify(dlqReplayService).replay(1000);
    }

    @Test
    void dlqReplayIsNotImplementedYet() {
        // the real service is still a TODO: this test must be updated when replay is implemented
        AdminDlqController controller = new AdminDlqController(new DlqReplayService());

        assertThatThrownBy(() -> controller.replay(10)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new DlqReplayService().replay(1)).isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("TODO");
    }
}

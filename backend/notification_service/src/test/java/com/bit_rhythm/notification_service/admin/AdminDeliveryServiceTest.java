package com.bit_rhythm.notification_service.admin;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.common.exception.NotificationException;
import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationService;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.delivery.DeliveryLogResponse;
import com.bit_rhythm.notification_service.delivery.DeliveryStatus;
import com.bit_rhythm.notification_service.delivery.NotificationLog;
import com.bit_rhythm.notification_service.delivery.NotificationLogRepository;
import com.bit_rhythm.notification_service.delivery.RequestPayloadCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminDeliveryServiceTest {

    @Mock NotificationLogRepository logRepository;
    @Mock NotificationService notificationService;
    @Mock RequestPayloadCodec payloadCodec;

    AdminDeliveryService service;

    @BeforeEach
    void setUp() {
        service = new AdminDeliveryService(logRepository, notificationService, payloadCodec);
    }

    private static NotificationLog log(long id, DeliveryStatus status, Channel channel, String payload) {
        return NotificationLog.builder().id(id).eventId("evt-1").userId(42L)
                .type(NotificationType.PASSWORD_CHANGED).channel(channel).status(status).attempts(1)
                .recipientMasked("j***@example.com").payload(payload).build();
    }

    private static void assertError(Throwable t, HttpStatus status, String code) {
        assertThat(t).isInstanceOfSatisfying(NotificationException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getCode()).isEqualTo(code);
        });
    }

    // =====================================================================================================
    @Nested
    class Search {

        private Pageable pageable;

        @BeforeEach
        void stubAllBranches() {
            when(logRepository.findAll(any(Pageable.class))).thenAnswer(i -> { pageable = i.getArgument(0); return Page.empty(); });
            when(logRepository.findByStatus(any(), any(Pageable.class))).thenAnswer(i -> { pageable = i.getArgument(1); return Page.empty(); });
            when(logRepository.findByUserId(any(), any(Pageable.class))).thenAnswer(i -> { pageable = i.getArgument(1); return Page.empty(); });
            when(logRepository.findByUserIdAndStatus(any(), any(), any(Pageable.class))).thenAnswer(i -> { pageable = i.getArgument(2); return Page.empty(); });
        }

        @Test
        void noFilterListsEverything() {
            service.search(null, null, 0, 20);

            verify(logRepository).findAll(any(Pageable.class));
            verify(logRepository, never()).findByStatus(any(), any(Pageable.class));
            verify(logRepository, never()).findByUserId(any(), any(Pageable.class));
        }

        @Test
        void statusFilterOnly() {
            service.search(DeliveryStatus.FAILED, null, 0, 20);

            verify(logRepository).findByStatus(org.mockito.ArgumentMatchers.eq(DeliveryStatus.FAILED), any(Pageable.class));
            verify(logRepository, never()).findAll(any(Pageable.class));
        }

        @Test
        void userFilterOnly() {
            service.search(null, 42L, 0, 20);

            verify(logRepository).findByUserId(org.mockito.ArgumentMatchers.eq(42L), any(Pageable.class));
        }

        @Test
        void userAndStatusFilterTogether() {
            service.search(DeliveryStatus.SENT, 42L, 0, 20);

            verify(logRepository).findByUserIdAndStatus(
                    org.mockito.ArgumentMatchers.eq(42L), org.mockito.ArgumentMatchers.eq(DeliveryStatus.SENT), any(Pageable.class));
            verify(logRepository, never()).findByStatus(any(), any(Pageable.class));
            verify(logRepository, never()).findByUserId(any(), any(Pageable.class));
        }

        @Test
        void newestRowsComeFirst() {
            service.search(null, null, 0, 20);

            assertThat(pageable.getSort().getOrderFor("id").getDirection()).isEqualTo(Sort.Direction.DESC);
        }

        @ParameterizedTest(name = "page {0}, size {1} -> page {2}, size {3}")
        @CsvSource({
                "0, 20, 0, 20", "3, 50, 3, 50", "5, 100, 5, 100",
                "-1, 20, 0, 20", "-100, 20, 0, 20",
                "0, 0, 0, 1", "0, -5, 0, 1",
                "0, 101, 0, 100", "2, 1000, 2, 100", "0, 2147483647, 0, 100"
        })
        void pageAndSizeAreClamped(int page, int size, int expectedPage, int expectedSize) {
            service.search(null, null, page, size);

            assertThat(pageable.getPageNumber()).isEqualTo(expectedPage);
            assertThat(pageable.getPageSize()).isEqualTo(expectedSize);
        }

        @Test
        void rowsAreReturnedAsAdminResponsesWithoutThePayload() {
            NotificationLog failed = log(5L, DeliveryStatus.FAILED, Channel.EMAIL, "{secret-link}");
            when(logRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(failed)));

            Page<DeliveryLogResponse> result = service.search(null, null, 0, 20);

            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).id()).isEqualTo(5L);
            assertThat(result.getContent().get(0).resendable()).isTrue();
            assertThat(result.getContent().get(0).toString()).doesNotContain("secret-link");
        }

        @Test
        void totalCountOfThePageIsKept() {
            when(logRepository.findAll(any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(log(1L, DeliveryStatus.SENT, Channel.EMAIL, null)),
                            org.springframework.data.domain.PageRequest.of(0, 1), 57));

            assertThat(service.search(null, null, 0, 1).getTotalElements()).isEqualTo(57);
        }
    }

    // =====================================================================================================
    @Nested
    class Resend {

        final NotificationRequest stored = request(NotificationType.PASSWORD_CHANGED);

        private NotificationLog failedRow() {
            NotificationLog failed = log(5L, DeliveryStatus.FAILED, Channel.IN_APP, "{json}");
            when(logRepository.findById(5L)).thenReturn(Optional.of(failed));
            when(payloadCodec.read("{json}")).thenReturn(stored);
            when(logRepository.changeStatus(5L, DeliveryStatus.FAILED, DeliveryStatus.PENDING)).thenReturn(1);
            return failed;
        }

        @Test
        void failedRowIsRedeliveredOnItsOwnChannelAndTheFreshRowIsReturned() {
            NotificationLog failed = failedRow();
            NotificationLog afterwards = log(5L, DeliveryStatus.SENT, Channel.IN_APP, null);
            when(logRepository.findById(5L)).thenReturn(Optional.of(failed), Optional.of(afterwards));

            DeliveryLogResponse response = service.resend(5L);

            verify(notificationService).redeliver(stored, Channel.IN_APP);
            assertThat(response.status()).isEqualTo(DeliveryStatus.SENT);
            assertThat(response.resendable()).isFalse();
        }

        @Test
        void stepsHappenInTheSafeOrder() {
            NotificationLog failed = failedRow();
            when(logRepository.findById(5L)).thenReturn(Optional.of(failed));

            service.resend(5L);

            InOrder order = inOrder(logRepository, payloadCodec, notificationService);
            order.verify(logRepository).findById(5L);
            order.verify(payloadCodec).read("{json}");
            order.verify(logRepository).changeStatus(5L, DeliveryStatus.FAILED, DeliveryStatus.PENDING);
            order.verify(notificationService).redeliver(stored, Channel.IN_APP);
            order.verify(logRepository).findById(5L);
        }

        @Test
        void failingAgainIsNotAnErrorForTheAdminButShowsTheNewFailure() {
            NotificationLog failed = failedRow();
            NotificationLog stillFailed = log(5L, DeliveryStatus.FAILED, Channel.IN_APP, "{json}");
            stillFailed.setErrorCode("IllegalStateException");
            stillFailed.setErrorMessage("smtp still down");
            when(logRepository.findById(5L)).thenReturn(Optional.of(failed), Optional.of(stillFailed));
            doThrow(new IllegalStateException("smtp still down")).when(notificationService).redeliver(any(), any());

            DeliveryLogResponse response = service.resend(5L);   // must not throw

            assertThat(response.status()).isEqualTo(DeliveryStatus.FAILED);
            assertThat(response.errorMessage()).isEqualTo("smtp still down");
            assertThat(response.resendable()).isTrue();
        }

        @Test
        void unknownLogIs404() {
            when(logRepository.findById(99L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.resend(99L)).satisfies(e -> assertError(e, HttpStatus.NOT_FOUND, "LOG_NOT_FOUND"));
            verifyNoInteractions(notificationService, payloadCodec);
        }

        @Test
        void alreadySentIs409() {
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, DeliveryStatus.SENT, Channel.EMAIL, "{json}")));

            assertThatThrownBy(() -> service.resend(5L)).satisfies(e -> assertError(e, HttpStatus.CONFLICT, "ALREADY_SENT"));
            verify(logRepository, never()).changeStatus(any(), any(), any());
            verifyNoInteractions(notificationService);
        }

        @Test
        void sentIsReportedAsSentEvenWhenThePayloadIsAlreadyGone() {
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, DeliveryStatus.SENT, Channel.EMAIL, null)));

            assertThatThrownBy(() -> service.resend(5L)).satisfies(e -> assertError(e, HttpStatus.CONFLICT, "ALREADY_SENT"));
        }

        @Test
        void missingPayloadIs422() {
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, DeliveryStatus.FAILED, Channel.EMAIL, null)));

            assertThatThrownBy(() -> service.resend(5L)).satisfies(e -> assertError(e, HttpStatus.UNPROCESSABLE_ENTITY, "PAYLOAD_NOT_AVAILABLE"));
            verify(logRepository, never()).changeStatus(any(), any(), any());
            verifyNoInteractions(notificationService);
        }

        @ParameterizedTest
        @EnumSource(value = DeliveryStatus.class, names = {"PENDING", "SKIPPED", "BOUNCED"})
        void rowsThatAreNotFailedAreRefusedWith409(DeliveryStatus status) {
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, status, Channel.EMAIL, "{json}")));
            when(payloadCodec.read("{json}")).thenReturn(stored);
            when(logRepository.changeStatus(5L, DeliveryStatus.FAILED, DeliveryStatus.PENDING)).thenReturn(0);   // not FAILED -> no row updated

            assertThatThrownBy(() -> service.resend(5L)).satisfies(e -> assertError(e, HttpStatus.CONFLICT, "NOT_RESENDABLE"));
            verifyNoInteractions(notificationService);
        }

        @Test
        void secondAdminClickingAtTheSameTimeLosesTheRaceWith409() {
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, DeliveryStatus.FAILED, Channel.EMAIL, "{json}")));
            when(payloadCodec.read("{json}")).thenReturn(stored);
            when(logRepository.changeStatus(5L, DeliveryStatus.FAILED, DeliveryStatus.PENDING)).thenReturn(0);   // the other admin took it

            assertThatThrownBy(() -> service.resend(5L)).satisfies(e -> assertError(e, HttpStatus.CONFLICT, "NOT_RESENDABLE"));
            verify(notificationService, never()).redeliver(any(), any());
        }

        @Test
        void corruptStoredPayloadFailsBeforeTheRowIsTaken() {
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, DeliveryStatus.FAILED, Channel.EMAIL, "{broken")));
            when(payloadCodec.read("{broken")).thenThrow(new IllegalArgumentException("bad json"));

            assertThatThrownBy(() -> service.resend(5L)).isInstanceOf(IllegalArgumentException.class);
            verify(logRepository, never()).changeStatus(any(), any(), any());
        }

        @Test
        void rowDeletedWhileResendingIsReportedAsMissing() {
            NotificationLog failed = failedRow();
            when(logRepository.findById(5L)).thenReturn(Optional.of(failed), Optional.empty());

            assertThatThrownBy(() -> service.resend(5L)).isInstanceOf(NoSuchElementException.class);
        }

        @Test
        void requestRebuiltFromThePayloadIsWhatGetsSent() {
            failedRow();
            when(logRepository.findById(5L)).thenReturn(Optional.of(log(5L, DeliveryStatus.FAILED, Channel.IN_APP, "{json}")));

            service.resend(5L);

            ArgumentCaptor<NotificationRequest> sent = ArgumentCaptor.forClass(NotificationRequest.class);
            verify(notificationService).redeliver(sent.capture(), any());
            assertThat(sent.getValue()).isSameAs(stored);
        }
    }
}

package com.bit_rhythm.notification_service.core;

import com.bit_rhythm.notification_service.channel.Channel;
import com.bit_rhythm.notification_service.channel.ChannelSender;
import com.bit_rhythm.notification_service.channel.DeliveryResult;
import com.bit_rhythm.notification_service.channel.RenderedContent;
import com.bit_rhythm.notification_service.common.exception.NotificationException;
import com.bit_rhythm.notification_service.delivery.DeliveryLogResponse;
import com.bit_rhythm.notification_service.delivery.DeliveryStatus;
import com.bit_rhythm.notification_service.delivery.NotificationLog;
import com.bit_rhythm.notification_service.delivery.NotificationLogRepository;
import com.bit_rhythm.notification_service.delivery.RequestPayloadCodec;
import com.bit_rhythm.notification_service.template.TemplateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.bit_rhythm.notification_service.support.TestData.recipient;
import static com.bit_rhythm.notification_service.support.TestData.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceTest {

    /** What the log row looked like at the moment save() was called (the entity itself is mutated later). */
    record Snapshot(DeliveryStatus status, String payload, int attempts, NotificationLog entry) {
    }

    @Mock ChannelResolver channelResolver;
    @Mock NotificationLogRepository logRepository;
    @Mock TemplateService templateService;
    @Mock RequestPayloadCodec payloadCodec;
    @Mock ChannelSender emailSender;
    @Mock ChannelSender inAppSender;

    NotificationService service;
    final List<Snapshot> saved = new ArrayList<>();

    final NotificationRequest passwordChanged =
            request(NotificationType.PASSWORD_CHANGED, recipient(42L, "john@example.com", "en"), Map.of("k", "v"));

    @BeforeEach
    void setUp() {
        when(emailSender.channel()).thenReturn(Channel.EMAIL);
        when(inAppSender.channel()).thenReturn(Channel.IN_APP);
        service = new NotificationService(channelResolver, logRepository, templateService, payloadCodec,
                List.of(emailSender, inAppSender));
        Mockito.clearInvocations(emailSender, inAppSender);

        when(logRepository.findByEventIdAndChannel(any(), any())).thenReturn(Optional.empty());
        when(logRepository.save(any(NotificationLog.class))).thenAnswer(inv -> recordSave(inv.getArgument(0)));
        when(payloadCodec.write(any())).thenReturn("{json}");
        when(templateService.render(any(), any())).thenReturn(RenderedContent.email("subject", "<p>body</p>"));
        when(emailSender.send(any(), any())).thenReturn(new DeliveryResult("smtp", "mid-1"));
        when(inAppSender.send(any(), any())).thenReturn(new DeliveryResult("inbox", "77"));
    }

    private NotificationLog recordSave(NotificationLog log) {
        saved.add(new Snapshot(log.getStatus(), log.getPayload(), log.getAttempts(), log));
        return log;
    }

    private void channels(Channel... channels) {
        when(channelResolver.resolve(any())).thenReturn(List.of(channels));
    }

    private NotificationLog existing(DeliveryStatus status, Channel channel, int attempts, String payload) {
        NotificationLog log = NotificationLog.builder()
                .id(5L).eventId("evt-1").userId(42L).type(NotificationType.PASSWORD_CHANGED).channel(channel)
                .status(status).attempts(attempts).payload(payload)
                .errorCode("OldError").errorMessage("old message").build();
        when(logRepository.findByEventIdAndChannel("evt-1", channel)).thenReturn(Optional.of(log));
        return log;
    }

    // =====================================================================================================
    @Nested
    class HappyPath {

        @Test
        void emailIsRenderedSentAndLoggedAsSent() {
            channels(Channel.EMAIL);
            Instant before = Instant.now();

            service.handle(passwordChanged);

            verify(templateService).render(passwordChanged, Channel.EMAIL);
            verify(emailSender).send(passwordChanged, RenderedContent.email("subject", "<p>body</p>"));

            // two commits: the PENDING row first, then the SENT row
            assertThat(saved).extracting(Snapshot::status).containsExactly(DeliveryStatus.PENDING, DeliveryStatus.SENT);

            NotificationLog row = saved.get(0).entry();
            assertThat(row.getEventId()).isEqualTo("evt-1");
            assertThat(row.getUserId()).isEqualTo(42L);
            assertThat(row.getType()).isEqualTo(NotificationType.PASSWORD_CHANGED);
            assertThat(row.getChannel()).isEqualTo(Channel.EMAIL);
            assertThat(row.getRecipientMasked()).isEqualTo("j***@example.com");
            assertThat(row.getAttempts()).isEqualTo(1);
            assertThat(row.getProvider()).isEqualTo("smtp");
            assertThat(row.getProviderMessageId()).isEqualTo("mid-1");
            assertThat(row.getSentAt()).isBetween(before, Instant.now());
            assertThat(row.getErrorCode()).isNull();
            assertThat(row.getErrorMessage()).isNull();
        }

        @Test
        void requestIsStoredWhilePendingAndErasedOnceSent() {
            channels(Channel.EMAIL);

            service.handle(passwordChanged);

            assertThat(saved.get(0).payload()).isEqualTo("{json}");   // needed for an admin re-send
            assertThat(saved.get(1).payload()).isNull();              // one-time links / address no longer needed
            verify(payloadCodec).write(passwordChanged);
        }

        @Test
        void inAppRowStoresAUserReferenceInsteadOfTheEmail() {
            channels(Channel.IN_APP);
            when(templateService.render(any(), eq(Channel.IN_APP))).thenReturn(RenderedContent.inApp("t", "b"));

            service.handle(passwordChanged);

            NotificationLog row = saved.get(0).entry();
            assertThat(row.getChannel()).isEqualTo(Channel.IN_APP);
            assertThat(row.getRecipientMasked()).isEqualTo("user:42");
            assertThat(row.getProvider()).isEqualTo("inbox");
            assertThat(row.getProviderMessageId()).isEqualTo("77");
            assertThat(row.getStatus()).isEqualTo(DeliveryStatus.SENT);
        }

        @Test
        void everyChannelGetsItsOwnLogRowAndItsOwnSender() {
            channels(Channel.EMAIL, Channel.IN_APP);

            service.handle(passwordChanged);

            assertThat(saved).extracting(s -> s.entry().getChannel())
                    .containsExactly(Channel.EMAIL, Channel.EMAIL, Channel.IN_APP, Channel.IN_APP);
            assertThat(saved).extracting(Snapshot::status).containsExactly(
                    DeliveryStatus.PENDING, DeliveryStatus.SENT, DeliveryStatus.PENDING, DeliveryStatus.SENT);
            verify(emailSender).send(any(), any());
            verify(inAppSender).send(any(), any());
        }

        @Test
        void channelsAreDeliveredInTheResolvedOrder() {
            channels(Channel.IN_APP, Channel.EMAIL);

            service.handle(passwordChanged);

            InOrder order = inOrder(inAppSender, emailSender);
            order.verify(inAppSender).send(any(), any());
            order.verify(emailSender).send(any(), any());
        }

        @Test
        void renderHappensBeforeSendAndLogBeforeBoth() {
            channels(Channel.EMAIL);

            service.handle(passwordChanged);

            InOrder order = inOrder(logRepository, templateService, emailSender);
            order.verify(logRepository).save(any(NotificationLog.class));       // PENDING row
            order.verify(templateService).render(any(), any());
            order.verify(emailSender).send(any(), any());
            order.verify(logRepository).save(any(NotificationLog.class));       // SENT row
        }
    }

    // =====================================================================================================
    @Nested
    class NothingToDeliver {

        @Test
        void noResolvedChannelMeansNoWorkAtAll() {
            channels();

            service.handle(passwordChanged);

            verifyNoInteractions(logRepository, templateService, emailSender, inAppSender, payloadCodec);
        }
    }

    // =====================================================================================================
    @Nested
    class Idempotency {

        @Test
        void alreadySentEventAndChannelIsSkipped() {
            channels(Channel.EMAIL);
            existing(DeliveryStatus.SENT, Channel.EMAIL, 1, null);

            service.handle(passwordChanged);

            verifyNoInteractions(templateService, emailSender, payloadCodec);
            verify(logRepository, never()).save(any(NotificationLog.class));
        }

        @Test
        void redeliveredEventIsNotSentTwiceOnAnyChannel() {
            channels(Channel.EMAIL, Channel.IN_APP);
            existing(DeliveryStatus.SENT, Channel.EMAIL, 1, null);
            existing(DeliveryStatus.SENT, Channel.IN_APP, 1, null);

            service.handle(passwordChanged);
            service.handle(passwordChanged);

            verifyNoInteractions(emailSender, inAppSender);
        }

        @Test
        void sentChannelIsSkippedWhileTheFailedOneIsResumed() {
            channels(Channel.EMAIL, Channel.IN_APP);
            existing(DeliveryStatus.SENT, Channel.EMAIL, 1, null);
            NotificationLog failedInApp = existing(DeliveryStatus.FAILED, Channel.IN_APP, 1, "{old}");

            service.handle(passwordChanged);

            verify(emailSender, never()).send(any(), any());
            verify(inAppSender).send(any(), any());
            assertThat(failedInApp.getStatus()).isEqualTo(DeliveryStatus.SENT);
            assertThat(failedInApp.getAttempts()).isEqualTo(2);
        }

        @Test
        void concurrentConsumerInsertingTheSameRowFirstMakesUsSkipSilently() {
            channels(Channel.EMAIL);
            when(logRepository.save(any(NotificationLog.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

            service.handle(passwordChanged);   // must not throw

            verifyNoInteractions(templateService, emailSender);
        }

        @Test
        void duplicateOnOneChannelDoesNotStopTheNextChannel() {
            channels(Channel.EMAIL, Channel.IN_APP);
            when(logRepository.save(any(NotificationLog.class)))
                    .thenThrow(new DataIntegrityViolationException("duplicate"))   // EMAIL insert loses the race
                    .thenAnswer(inv -> recordSave(inv.getArgument(0)));            // IN_APP goes on normally

            service.handle(passwordChanged);

            verify(emailSender, never()).send(any(), any());
            verify(inAppSender).send(any(), any());
        }

        @Test
        void eventIdAndChannelTogetherFormTheLookupKey() {
            channels(Channel.EMAIL, Channel.IN_APP);

            service.handle(passwordChanged);

            verify(logRepository).findByEventIdAndChannel("evt-1", Channel.EMAIL);
            verify(logRepository).findByEventIdAndChannel("evt-1", Channel.IN_APP);
        }
    }

    // =====================================================================================================
    @Nested
    class RetryOfAnEarlierAttempt {

        @ParameterizedTest
        @EnumSource(value = DeliveryStatus.class, names = {"PENDING", "FAILED", "SKIPPED", "BOUNCED"})
        void everyStatusExceptSentIsResumedOnTheSameRow(DeliveryStatus previous) {
            channels(Channel.EMAIL);
            NotificationLog row = existing(previous, Channel.EMAIL, 2, "{old}");

            service.handle(passwordChanged);

            assertThat(saved).extracting(s -> s.entry()).containsOnly(row);   // same row, no new insert
            assertThat(saved).extracting(Snapshot::status).containsExactly(DeliveryStatus.PENDING, DeliveryStatus.SENT);
            assertThat(saved.get(0).attempts()).isEqualTo(3);
        }

        @Test
        void successfulRetryClearsPreviousErrorAndPayload() {
            channels(Channel.EMAIL);
            NotificationLog row = existing(DeliveryStatus.FAILED, Channel.EMAIL, 1, "{old}");

            service.handle(passwordChanged);

            assertThat(row.getStatus()).isEqualTo(DeliveryStatus.SENT);
            assertThat(row.getErrorCode()).isNull();
            assertThat(row.getErrorMessage()).isNull();
            assertThat(row.getPayload()).isNull();
            assertThat(row.getProviderMessageId()).isEqualTo("mid-1");
        }

        @Test
        void existingPayloadIsKeptNotRewritten() {
            channels(Channel.EMAIL);
            existing(DeliveryStatus.FAILED, Channel.EMAIL, 1, "{old}");

            service.handle(passwordChanged);

            assertThat(saved.get(0).payload()).isEqualTo("{old}");
            verify(payloadCodec, never()).write(any());
        }

        @Test
        void missingPayloadIsSerializedAgainOnRetry() {
            channels(Channel.EMAIL);
            existing(DeliveryStatus.FAILED, Channel.EMAIL, 1, null);

            service.handle(passwordChanged);

            assertThat(saved.get(0).payload()).isEqualTo("{json}");
            verify(payloadCodec).write(passwordChanged);
        }

        @Test
        void attemptsKeepCountingAcrossRetries() {
            channels(Channel.EMAIL);
            NotificationLog row = existing(DeliveryStatus.FAILED, Channel.EMAIL, 1, "{old}");
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException("down"));

            for (int i = 0; i < 3; i++) {
                assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);
            }

            assertThat(row.getAttempts()).isEqualTo(4);
            assertThat(row.getStatus()).isEqualTo(DeliveryStatus.FAILED);
        }

        @Test
        void redeliverRunsTheSamePipelineForExactlyOneChannel() {
            NotificationLog row = existing(DeliveryStatus.PENDING, Channel.IN_APP, 1, "{old}");   // admin set it to PENDING

            service.redeliver(passwordChanged, Channel.IN_APP);

            verifyNoInteractions(channelResolver, emailSender);
            verify(inAppSender).send(any(), any());
            assertThat(row.getStatus()).isEqualTo(DeliveryStatus.SENT);
            assertThat(row.getAttempts()).isEqualTo(2);
        }

        @Test
        void redeliverOfAnAlreadySentChannelDoesNothing() {
            existing(DeliveryStatus.SENT, Channel.EMAIL, 1, null);

            service.redeliver(passwordChanged, Channel.EMAIL);

            verifyNoInteractions(emailSender, templateService);
        }
    }

    // =====================================================================================================
    @Nested
    class Failures {

        @Test
        void senderFailureIsRecordedAndRethrownForKafkaRetry() {
            channels(Channel.EMAIL);
            IllegalStateException failure = new IllegalStateException("SMTP send failed");
            when(emailSender.send(any(), any())).thenThrow(failure);

            assertThatThrownBy(() -> service.handle(passwordChanged)).isSameAs(failure);

            NotificationLog row = saved.get(0).entry();
            assertThat(saved).extracting(Snapshot::status).containsExactly(DeliveryStatus.PENDING, DeliveryStatus.FAILED);
            assertThat(row.getErrorCode()).isEqualTo("IllegalStateException");
            assertThat(row.getErrorMessage()).isEqualTo("SMTP send failed");
            assertThat(row.getSentAt()).isNull();
            assertThat(row.getProvider()).isNull();
        }

        @Test
        void failedRowKeepsThePayloadSoItCanBeResent() {
            channels(Channel.EMAIL);
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException("down"));

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            NotificationLog row = saved.get(0).entry();
            assertThat(row.getPayload()).isEqualTo("{json}");
            assertThat(DeliveryLogResponse.from(row).resendable()).isTrue();
        }

        @Test
        void renderFailureIsRecordedAndTheSenderIsNeverCalled() {
            channels(Channel.EMAIL);
            NotificationException missingVariable = new NotificationException(
                    HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING", "variable 'x' missing");
            when(templateService.render(any(), any())).thenThrow(missingVariable);

            assertThatThrownBy(() -> service.handle(passwordChanged)).isSameAs(missingVariable);

            verifyNoInteractions(emailSender);
            assertThat(saved.get(1).status()).isEqualTo(DeliveryStatus.FAILED);
            assertThat(saved.get(0).entry().getErrorCode()).isEqualTo("NotificationException");
        }

        @Test
        void failureOfTheFirstChannelStopsTheLaterChannels() {
            channels(Channel.EMAIL, Channel.IN_APP);
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException("down"));

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            verify(inAppSender, never()).send(any(), any());
            verify(logRepository, times(2)).save(any(NotificationLog.class));   // only the EMAIL row: PENDING + FAILED
        }

        @Test
        void failureOfALaterChannelKeepsTheEarlierChannelSent() {
            channels(Channel.EMAIL, Channel.IN_APP);
            when(inAppSender.send(any(), any())).thenThrow(new IllegalStateException("redis down"));

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            assertThat(saved).extracting(s -> s.entry().getChannel() + ":" + s.status()).containsExactly(
                    "EMAIL:PENDING", "EMAIL:SENT", "IN_APP:PENDING", "IN_APP:FAILED");
        }

        @ParameterizedTest
        @ValueSource(ints = {1, 100, 511, 512})
        void errorMessagesUpToTheLimitAreStoredUnchanged(int length) {
            channels(Channel.EMAIL);
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException("x".repeat(length)));

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            assertThat(saved.get(0).entry().getErrorMessage()).hasSize(length);
        }

        @ParameterizedTest
        @ValueSource(ints = {513, 1000, 100_000})
        void longerErrorMessagesAreTruncatedTo512(int length) {
            channels(Channel.EMAIL);
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException("x".repeat(length)));

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            assertThat(saved.get(0).entry().getErrorMessage()).hasSize(512);
        }

        @Test
        void exceptionWithoutMessageStoresNullMessage() {
            channels(Channel.EMAIL);
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException());

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            assertThat(saved.get(0).entry().getErrorMessage()).isNull();
            assertThat(saved.get(0).entry().getErrorCode()).isEqualTo("IllegalStateException");
        }

        @Test
        void channelWithoutARegisteredSenderEndsAsFailedRow() {
            // only the EMAIL sender is registered, the resolver asks for IN_APP
            NotificationService onlyEmail = new NotificationService(
                    channelResolver, logRepository, templateService, payloadCodec, List.of(emailSender));
            channels(Channel.IN_APP);

            assertThatThrownBy(() -> onlyEmail.handle(passwordChanged)).isInstanceOf(NullPointerException.class);

            assertThat(saved.get(0).entry().getStatus()).isEqualTo(DeliveryStatus.FAILED);
            assertThat(saved.get(0).entry().getErrorCode()).isEqualTo("NullPointerException");
        }

        @Test
        void aSecondSenderForTheSameChannelReplacesTheFirst() {
            ChannelSender otherEmail = Mockito.mock(ChannelSender.class);
            when(otherEmail.channel()).thenReturn(Channel.EMAIL);
            when(otherEmail.send(any(), any())).thenReturn(new DeliveryResult("other", "o-1"));
            NotificationService withTwo = new NotificationService(
                    channelResolver, logRepository, templateService, payloadCodec, List.of(emailSender, otherEmail));
            channels(Channel.EMAIL);

            withTwo.handle(passwordChanged);

            verify(otherEmail).send(any(), any());
            verify(emailSender, never()).send(any(), any());
        }
    }

    // =====================================================================================================
    @Nested
    class PayloadSerialization {

        @Test
        void unserializableRequestDoesNotBlockTheDelivery() {
            channels(Channel.EMAIL);
            when(payloadCodec.write(any())).thenThrow(new IllegalStateException("cannot serialize"));

            service.handle(passwordChanged);

            verify(emailSender).send(any(), any());
            assertThat(saved).extracting(Snapshot::status).containsExactly(DeliveryStatus.PENDING, DeliveryStatus.SENT);
            assertThat(saved.get(0).payload()).isNull();
        }

        @Test
        void failedDeliveryWithoutStoredPayloadIsNotResendable() {
            channels(Channel.EMAIL);
            when(payloadCodec.write(any())).thenThrow(new IllegalStateException("cannot serialize"));
            when(emailSender.send(any(), any())).thenThrow(new IllegalStateException("down"));

            assertThatThrownBy(() -> service.handle(passwordChanged)).isInstanceOf(IllegalStateException.class);

            NotificationLog row = saved.get(0).entry();
            assertThat(row.getStatus()).isEqualTo(DeliveryStatus.FAILED);
            assertThat(row.getPayload()).isNull();
            assertThat(DeliveryLogResponse.from(row).resendable()).isFalse();
        }
    }
}

package com.bit_rhythm.user_service.event.outbox;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.bit_rhythm.user_service.support.TestFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OutboxPollingWorkerTest {

    @Mock UserOutboxRepository outboxRepository;
    @Mock KafkaTemplate<String, String> kafkaTemplate;
    OutboxPollingWorker worker;

    @BeforeEach
    void setUp() {
        worker = new OutboxPollingWorker(outboxRepository, kafkaTemplate, properties());
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
    }

    @AfterEach
    void clearInterruptFlag() {
        Thread.interrupted();
    }

    private static UserOutboxEntity row(long id, String aggregateType, String aggregateId, String payload) {
        return new UserOutboxEntity(id, aggregateType, aggregateId, "SOME_EVENT", payload, 0, LocalDateTime.now());
    }

    @Test
    void nothingToPublish_doesNothing() {
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of());

        worker.processOutboxEvents();

        verifyNoInteractions(kafkaTemplate);
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void notificationRow_goesToTheNotificationTopic_keyedByAggregateId_thenIsMarkedProcessed() {
        UserOutboxEntity e = row(1, "NOTIFICATION", "2", "{\"a\":1}");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));

        worker.processOutboxEvents();

        verify(kafkaTemplate).send("notification.events", "2", "{\"a\":1}");
        verify(outboxRepository).save(e);
        assertThat(e.isProcessed()).isEqualTo(1);
    }

    @Test
    void userRow_goesToTheUserEventsTopic() {
        UserOutboxEntity e = row(1, "USER", "9", "{\"b\":2}");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));

        worker.processOutboxEvents();

        verify(kafkaTemplate).send("user.events", "9", "{\"b\":2}");
        assertThat(e.isProcessed()).isEqualTo(1);
    }

    @Test
    void severalRows_sentInTheOrderTheyWereRead() {
        UserOutboxEntity a = row(1, "NOTIFICATION", "2", "p1");
        UserOutboxEntity b = row(2, "USER", "3", "p2");
        UserOutboxEntity c = row(3, "NOTIFICATION", "2", "p3");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(a, b, c));

        worker.processOutboxEvents();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(kafkaTemplate);
        order.verify(kafkaTemplate).send("notification.events", "2", "p1");
        order.verify(kafkaTemplate).send("user.events", "3", "p2");
        order.verify(kafkaTemplate).send("notification.events", "2", "p3");
        assertThat(List.of(a, b, c)).allSatisfy(e -> assertThat(e.isProcessed()).isEqualTo(1));
    }

    @Test
    void brokerFailure_leavesTheRowUnprocessed_andTheNextRowIsStillTried() {
        UserOutboxEntity failing = row(1, "NOTIFICATION", "2", "bad");
        UserOutboxEntity fine = row(2, "NOTIFICATION", "3", "good");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(failing, fine));
        when(kafkaTemplate.send("notification.events", "2", "bad"))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        assertThatCode(() -> worker.processOutboxEvents()).doesNotThrowAnyException();

        assertThat(failing.isProcessed()).isZero();
        assertThat(fine.isProcessed()).isEqualTo(1);
        verify(outboxRepository, never()).save(failing);
        verify(outboxRepository).save(fine);
    }

    @Test
    void synchronousSendException_isAlsoContained() {
        UserOutboxEntity e = row(1, "NOTIFICATION", "2", "p");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("producer closed"));

        assertThatCode(() -> worker.processOutboxEvents()).doesNotThrowAnyException();
        assertThat(e.isProcessed()).isZero();
    }

    @Test
    void sendThatNeverCompletes_isAbandonedByTheTimeoutPath_notBlockedForever() {
        // a future that never completes + an interrupted thread makes get(timeout) return immediately
        UserOutboxEntity first = row(1, "NOTIFICATION", "2", "p1");
        UserOutboxEntity second = row(2, "NOTIFICATION", "3", "p2");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(first, second));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(new CompletableFuture<>());

        Thread.currentThread().interrupt();
        worker.processOutboxEvents();

        // interrupted: the worker stops, restores the interrupt flag, and leaves BOTH rows for the next run
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertThat(first.isProcessed()).isZero();
        assertThat(second.isProcessed()).isZero();
        verify(kafkaTemplate, times(1)).send(anyString(), anyString(), anyString());
    }

    @Test
    void artistAggregate_isNotSentAnywhere_yet() {
        UserOutboxEntity e = row(1, "ARTIST", "7", "p");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));

        worker.processOutboxEvents();

        verifyNoInteractions(kafkaTemplate);
    }

    /**
     * SUSPECTED ISSUE: a row whose aggregate type is not a known value ("TYPO", or a value of an older/newer version)
     * makes AggregateType.fromName() return null, which the switch treats as "nothing to do" and the row is then marked
     * processed: the event is silently lost (the 'default' branch that logs an error is unreachable for such a value).
     * Expected: the row stays unprocessed (or is parked) so someone notices. This test FAILS on the current code.
     */
    @Test
    void suspected_unknownAggregateTypeShouldNotBeMarkedAsProcessed() {
        UserOutboxEntity e = row(1, "TYPO", "7", "p");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));

        worker.processOutboxEvents();

        verifyNoInteractions(kafkaTemplate);
        assertThat(e.isProcessed()).isZero();
    }

    @Test
    void marksProcessedOnlyAfterTheBrokerAcknowledged() {
        UserOutboxEntity e = row(1, "NOTIFICATION", "2", "p");
        when(outboxRepository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));
        ArgumentCaptor<UserOutboxEntity> saved = ArgumentCaptor.forClass(UserOutboxEntity.class);

        worker.processOutboxEvents();

        verify(kafkaTemplate).send(eq("notification.events"), eq("2"), eq("p"));
        verify(outboxRepository).save(saved.capture());
        assertThat(saved.getValue().isProcessed()).isEqualTo(1);
    }
}

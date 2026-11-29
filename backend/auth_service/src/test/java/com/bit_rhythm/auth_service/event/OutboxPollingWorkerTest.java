package com.bit_rhythm.auth_service.event;

import com.bit_rhythm.auth_service.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OutboxPollingWorkerTest {

    @Mock private AuthOutboxRepository repository;
    @Mock private KafkaTemplate<String, String> kafka;

    private OutboxPollingWorker worker;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(Duration.ofHours(1), "v", "r",
                new AppProperties.Topics("notification.events", "auth.events"),
                new AppProperties.Admin("e", "u", "p"), new AppProperties.RateLimit(false, List.of()));
        worker = new OutboxPollingWorker(repository, kafka, props);
    }

    private static AuthOutboxEntity event(long id, String aggregateType, String aggregateId, String payload) {
        return new AuthOutboxEntity(id, aggregateType, aggregateId, "SOME_EVENT", payload, 0, LocalDateTime.now());
    }

    private static CompletableFuture<SendResult<String, String>> ok() {
        return CompletableFuture.completedFuture(null);
    }

    @Test
    void doesNothingWhenThereAreNoPendingEvents() {
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of());

        worker.processOutboxEvents();

        verifyNoInteractions(kafka);
        verify(repository, never()).save(any());
    }

    @Test
    void userEventsGoToTheAuthEventsTopicKeyedByAggregateId() {
        AuthOutboxEntity e = event(1, "USER", "42", "{\"a\":1}");
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(ok());

        worker.processOutboxEvents();

        verify(kafka).send("auth.events", "42", "{\"a\":1}");
        assertEquals(1, e.isProcessed());
        verify(repository).save(e);
    }

    @Test
    void notificationEventsGoToTheNotificationTopic() {
        AuthOutboxEntity e = event(1, "NOTIFICATION", "42", "{\"n\":1}");
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(ok());

        worker.processOutboxEvents();

        verify(kafka).send("notification.events", "42", "{\"n\":1}");
        assertEquals(1, e.isProcessed());
    }

    @Test
    void aFailedSendLeavesTheEventPendingAndTheNextEventIsStillProcessed() {
        AuthOutboxEntity failing = event(1, "USER", "1", "p1");
        AuthOutboxEntity fine = event(2, "USER", "2", "p2");
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of(failing, fine));
        when(kafka.send(anyString(), eq("1"), anyString())).thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));
        when(kafka.send(anyString(), eq("2"), anyString())).thenReturn(ok());

        worker.processOutboxEvents();

        assertEquals(0, failing.isProcessed());
        assertEquals(1, fine.isProcessed());
        verify(repository, never()).save(failing);
        verify(repository).save(fine);
    }

    @Test
    void synchronousSendExceptionsAreAlsoContained() {
        AuthOutboxEntity e = event(1, "USER", "1", "p");
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));
        when(kafka.send(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("serializer"));

        assertDoesNotThrow(() -> worker.processOutboxEvents());
        assertEquals(0, e.isProcessed());
    }

    @Test
    @SuppressWarnings("unchecked")
    void interruptionStopsTheBatchAndRestoresTheInterruptFlag() throws Exception {
        AuthOutboxEntity first = event(1, "USER", "1", "p1");
        AuthOutboxEntity second = event(2, "USER", "2", "p2");
        CompletableFuture<SendResult<String, String>> interrupted = mock(CompletableFuture.class);
        when(interrupted.get(anyLong(), any(TimeUnit.class))).thenThrow(new InterruptedException());
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of(first, second));
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(interrupted);

        try {
            worker.processOutboxEvents();
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted(); // clear the flag so it does not leak into other tests
        }

        verify(kafka, times(1)).send(anyString(), anyString(), anyString());
        assertEquals(0, first.isProcessed());
        assertEquals(0, second.isProcessed());
    }

    /**
     * Documents CURRENT behaviour: an event with an unknown aggregate type is not sent anywhere but is still
     * marked as processed, i.e. it is silently dropped. Consider failing loudly instead.
     */
    @Test
    void unknownAggregateTypeIsMarkedProcessedWithoutBeingSent() {
        AuthOutboxEntity e = event(1, "SOMETHING_ELSE", "1", "p");
        when(repository.findAndLockUnpublishedEvents()).thenReturn(List.of(e));

        worker.processOutboxEvents();

        verifyNoInteractions(kafka);
        assertEquals(1, e.isProcessed());
    }
}

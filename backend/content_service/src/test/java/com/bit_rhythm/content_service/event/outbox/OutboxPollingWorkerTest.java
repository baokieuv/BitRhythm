package com.bit_rhythm.content_service.event.outbox;

import com.bit_rhythm.content_service.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OutboxPollingWorkerTest {

    @Mock ContentOutboxRepository outboxRepository;
    @Mock KafkaTemplate<String, String> kafkaTemplate;

    OutboxPollingWorker worker;

    @BeforeEach
    void setUp() {
        worker = new OutboxPollingWorker(outboxRepository, kafkaTemplate, TestData.properties());
    }

    private static ContentOutboxEntity row(long id, String aggregateId, String payload) {
        ContentOutboxEntity e = new ContentOutboxEntity();
        e.setEventId(id);
        e.setAggregateType("Track");
        e.setAggregateId(aggregateId);
        e.setEventType("TRACK_PUBLISHED");
        e.setPayload(payload);
        e.setIsProcessed(0);
        return e;
    }

    private static CompletableFuture<SendResult<String, String>> sent() {
        return CompletableFuture.completedFuture(null);
    }

    @Test
    void nothingToPublishDoesNothing() {
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of());

        worker.processOutboxEvents();

        verifyNoInteractions(kafkaTemplate);
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void readsAtMostFiftyRowsPerRun() {
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of());

        worker.processOutboxEvents();

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(outboxRepository).findAndLockUnpublishedEvents(pageable.capture());
        assertEquals(50, pageable.getValue().getPageSize());
    }

    @Test
    void aPublishedRowIsSentToTheContentTopicKeyedByTheAggregateAndMarkedProcessed() {
        ContentOutboxEntity e = row(1, "7", "{\"x\":1}");
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of(e));
        when(kafkaTemplate.send("content.events", "7", "{\"x\":1}")).thenReturn(sent());

        worker.processOutboxEvents();

        assertEquals(1, e.isProcessed());
        verify(outboxRepository).save(e);
    }

    @Test
    void aFailedSendLeavesTheRowUnprocessedAndTheNextRowsAreStillTried() {
        ContentOutboxEntity bad = row(1, "7", "bad");
        ContentOutboxEntity good = row(2, "8", "good");
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of(bad, good));
        when(kafkaTemplate.send("content.events", "7", "bad")).thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));
        when(kafkaTemplate.send("content.events", "8", "good")).thenReturn(sent());

        assertDoesNotThrow(() -> worker.processOutboxEvents());
        assertEquals(0, bad.isProcessed());
        assertEquals(1, good.isProcessed());
        verify(outboxRepository, never()).save(bad);
        verify(outboxRepository).save(good);
    }

    @Test
    void aSendThatThrowsImmediatelyIsHandledToo() {
        ContentOutboxEntity e = row(1, "7", "p");
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of(e));
        when(kafkaTemplate.send(any(String.class), any(String.class), any(String.class))).thenThrow(new IllegalStateException("producer closed"));

        assertDoesNotThrow(() -> worker.processOutboxEvents());
        assertEquals(0, e.isProcessed());
    }

    @Test
    void aTimeoutLeavesTheRowForTheNextRun() throws Exception {
        ContentOutboxEntity e = row(1, "7", "p");
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of(e));
        @SuppressWarnings("unchecked")
        CompletableFuture<SendResult<String, String>> slow = mock(CompletableFuture.class);
        when(slow.get(anyLong(), any(TimeUnit.class))).thenThrow(new TimeoutException());
        when(kafkaTemplate.send("content.events", "7", "p")).thenReturn(slow);

        assertDoesNotThrow(() -> worker.processOutboxEvents());
        assertEquals(0, e.isProcessed());
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void anInterruptStopsTheRunAndKeepsTheInterruptFlag() throws Exception {
        ContentOutboxEntity first = row(1, "7", "p1");
        ContentOutboxEntity second = row(2, "8", "p2");
        when(outboxRepository.findAndLockUnpublishedEvents(any(Pageable.class))).thenReturn(List.of(first, second));
        @SuppressWarnings("unchecked")
        CompletableFuture<SendResult<String, String>> interrupted = mock(CompletableFuture.class);
        when(interrupted.get(anyLong(), any(TimeUnit.class))).thenThrow(new InterruptedException());
        when(kafkaTemplate.send("content.events", "7", "p1")).thenReturn(interrupted);

        try {
            worker.processOutboxEvents();

            assertTrue(Thread.currentThread().isInterrupted());
            verify(kafkaTemplate, never()).send("content.events", "8", "p2");
        } finally {
            Thread.interrupted();   // do not leak the flag into other tests
        }
    }
}

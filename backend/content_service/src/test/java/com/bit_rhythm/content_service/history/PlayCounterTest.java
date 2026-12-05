package com.bit_rhythm.content_service.history;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlayCounterTest {

    @Mock StringRedisTemplate redis;
    @Mock ValueOperations<String, String> values;
    @Mock Cursor<String> cursor;

    PlayCounter counter;

    @BeforeEach
    void setUp() {
        counter = new PlayCounter(redis);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.scan(any(ScanOptions.class))).thenReturn(cursor);
    }

    private void stubScan(String... keys) {
        Iterator<String> it = List.of(keys).iterator();
        when(cursor.hasNext()).thenAnswer(i -> it.hasNext());
        when(cursor.next()).thenAnswer(i -> it.next());
    }

    @Test
    void theFirstPlayInTheWindowWins() {
        when(values.setIfAbsent("plays:seen:1:500", "1", Duration.ofMinutes(10))).thenReturn(true);

        assertTrue(counter.markFirstPlayInWindow(1L, 500L));
    }

    @Test
    void aRepeatInTheWindowLoses() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);

        assertFalse(counter.markFirstPlayInWindow(1L, 500L));
    }

    @Test
    void aNullAnswerFromRedisIsNotAFirstPlay() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(null);

        assertFalse(counter.markFirstPlayInWindow(1L, 500L));
    }

    @Test
    void theMarkerIsPerUserAndPerTrack() {
        counter.markFirstPlayInWindow(1L, 500L);
        counter.markFirstPlayInWindow(2L, 500L);
        counter.markFirstPlayInWindow(1L, 501L);

        verify(values).setIfAbsent(eq("plays:seen:1:500"), anyString(), any(Duration.class));
        verify(values).setIfAbsent(eq("plays:seen:2:500"), anyString(), any(Duration.class));
        verify(values).setIfAbsent(eq("plays:seen:1:501"), anyString(), any(Duration.class));
    }

    @Test
    void incrementAddsOneToThePendingCounterOfTheTrack() {
        counter.increment(500L);

        verify(values).increment("plays:pending:500");
    }

    @Test
    void addPutsPlaysBackOnThePendingCounter() {
        counter.add(500L, 7L);

        verify(values).increment("plays:pending:500", 7L);
    }

    @Test
    void drainReturnsTheTotalsAndTakesEachKeyWithGetAndDelete() {
        stubScan("plays:pending:1", "plays:pending:2");
        when(values.getAndDelete("plays:pending:1")).thenReturn("5");
        when(values.getAndDelete("plays:pending:2")).thenReturn("12");

        Map<Long, Long> totals = counter.drain();

        assertEquals(Map.of(1L, 5L, 2L, 12L), totals);
        verify(values, never()).get(anyString());
        verify(cursor).close();
    }

    @Test
    void drainScansOnlyThePendingKeys() {
        stubScan();

        counter.drain();

        ArgumentCaptor<ScanOptions> options = ArgumentCaptor.forClass(ScanOptions.class);
        verify(redis).scan(options.capture());
        assertEquals("plays:pending:*", options.getValue().getPattern());
    }

    @Test
    void drainOfNothingIsEmpty() {
        stubScan();

        assertTrue(counter.drain().isEmpty());
    }

    @Test
    void drainSkipsAKeyAnotherInstanceTookFirst() {
        stubScan("plays:pending:1", "plays:pending:2");
        when(values.getAndDelete("plays:pending:1")).thenReturn(null);
        when(values.getAndDelete("plays:pending:2")).thenReturn("3");

        assertEquals(Map.of(2L, 3L), counter.drain());
    }

    @Test
    void drainIgnoresZeroOrNegativeTotals() {
        stubScan("plays:pending:1", "plays:pending:2");
        when(values.getAndDelete("plays:pending:1")).thenReturn("0");
        when(values.getAndDelete("plays:pending:2")).thenReturn("-4");

        assertTrue(counter.drain().isEmpty());
    }

    @Test
    void drainIgnoresMalformedKeysAndValuesWithoutStopping() {
        stubScan("plays:pending:abc", "plays:pending:2", "plays:pending:3");
        when(values.getAndDelete("plays:pending:abc")).thenReturn("4");
        when(values.getAndDelete("plays:pending:2")).thenReturn("not-a-number");
        when(values.getAndDelete("plays:pending:3")).thenReturn("9");

        assertEquals(Map.of(3L, 9L), counter.drain());
    }
}

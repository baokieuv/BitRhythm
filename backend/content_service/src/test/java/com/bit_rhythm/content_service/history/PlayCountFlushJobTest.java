package com.bit_rhythm.content_service.history;

import com.bit_rhythm.content_service.track.TrackRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlayCountFlushJobTest {

    @Mock PlayCounter playCounter;
    @Mock TrackRepository trackRepository;

    PlayCountFlushJob job;

    @BeforeEach
    void setUp() {
        job = new PlayCountFlushJob(playCounter, trackRepository);
    }

    @Test
    void flushWritesOneAtomicUpdatePerTrack() {
        when(playCounter.drain()).thenReturn(Map.of(1L, 5L, 2L, 12L));

        job.flush();

        verify(trackRepository).addPlays(1L, 5L);
        verify(trackRepository).addPlays(2L, 12L);
        verifyNoMoreInteractions(trackRepository);
    }

    @Test
    void flushOfNothingTouchesNoTrack() {
        when(playCounter.drain()).thenReturn(Map.of());

        job.flush();

        verifyNoInteractions(trackRepository);
    }

    @Test
    void aFailingDrainEndsTheRunQuietly() {
        when(playCounter.drain()).thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> job.flush());

        verifyNoInteractions(trackRepository);
    }

    @Test
    void aFailingTrackGivesItsPlaysBackAndTheOthersAreStillWritten() {
        Map<Long, Long> drained = new LinkedHashMap<>();
        drained.put(1L, 5L);
        drained.put(2L, 12L);
        drained.put(3L, 1L);
        when(playCounter.drain()).thenReturn(drained);
        when(trackRepository.addPlays(2L, 12L)).thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(() -> job.flush());

        verify(trackRepository).addPlays(1L, 5L);
        verify(trackRepository).addPlays(3L, 1L);
        verify(playCounter).add(2L, 12L);
        verify(playCounter, never()).add(eq1(1L), anyLong());
        verify(playCounter, never()).add(eq1(3L), anyLong());
    }

    @Test
    void ifGivingThePlaysBackFailsTooTheJobStillFinishes() {
        when(playCounter.drain()).thenReturn(Map.of(2L, 12L));
        when(trackRepository.addPlays(2L, 12L)).thenThrow(new RuntimeException("db down"));
        doThrow(new RuntimeException("redis down")).when(playCounter).add(2L, 12L);

        assertDoesNotThrow(() -> job.flush());
    }

    private static long eq1(long value) {
        return org.mockito.ArgumentMatchers.eq(value);
    }
}

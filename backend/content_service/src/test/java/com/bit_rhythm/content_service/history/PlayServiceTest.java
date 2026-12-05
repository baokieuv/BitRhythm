package com.bit_rhythm.content_service.history;

import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
import com.bit_rhythm.content_service.track.TrackService;
import com.bit_rhythm.content_service.track.dto.TrackResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlayServiceTest {

    private static final long USER = 1L;
    private static final long TRACK_ID = 500L;
    private static final long ARTIST_ID = 10L;

    @Mock TrackRepository trackRepository;
    @Mock PlayHistoryRepository playHistoryRepository;
    @Mock PlayCounter playCounter;
    @Mock TrackService trackService;

    PlayService service;

    @BeforeEach
    void setUp() {
        service = new PlayService(trackRepository, playHistoryRepository, playCounter, trackService, TestData.properties());
        when(playCounter.markFirstPlayInWindow(anyLong(), anyLong())).thenReturn(true);
        when(trackService.toResponses(anyList(), any())).thenReturn(List.of());
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private void stubTrack(ContentStatus status) {
        when(trackRepository.findByIdAndIsDeleted(eq(TRACK_ID), anyInt()))
                .thenReturn(Optional.of(TestData.track(TRACK_ID, ARTIST_ID, status)));
    }

    // ------------------------------------------------------------------ recordPlay

    @Test
    void aPlayBelowTheThresholdIsIgnored() {
        service.recordPlay(USER, TRACK_ID, 29);

        verifyNoInteractions(trackRepository, playHistoryRepository, playCounter);
    }

    @Test
    void aZeroOrNegativePositionIsIgnoredToo() {
        service.recordPlay(USER, TRACK_ID, 0);
        service.recordPlay(USER, TRACK_ID, -10);

        verifyNoInteractions(trackRepository, playHistoryRepository, playCounter);
    }

    @Test
    void aPlayBelowTheThresholdOfAnUnknownTrackIsStillIgnoredNotAnError() {
        when(trackRepository.findByIdAndIsDeleted(anyLong(), anyInt())).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> service.recordPlay(USER, 999L, 5));
    }

    @Test
    void aPlayExactlyAtTheThresholdIsCounted() {
        stubTrack(ContentStatus.PUBLISHED);

        service.recordPlay(USER, TRACK_ID, 30);

        verify(playHistoryRepository).save(any(PlayHistory.class));
        verify(playCounter).increment(TRACK_ID);
    }

    @Test
    void aCountedPlayWritesTheHistoryRowAndIncrementsTheCounter() {
        stubTrack(ContentStatus.PUBLISHED);

        service.recordPlay(USER, TRACK_ID, 200);

        ArgumentCaptor<PlayHistory> saved = ArgumentCaptor.forClass(PlayHistory.class);
        verify(playHistoryRepository).save(saved.capture());
        assertEquals(USER, saved.getValue().getUserId());
        assertEquals(TRACK_ID, saved.getValue().getTrackId());
        verify(playCounter).increment(TRACK_ID);
    }

    @Test
    void aRepeatedPlayInTheWindowIsNotCountedTwice() {
        stubTrack(ContentStatus.PUBLISHED);
        when(playCounter.markFirstPlayInWindow(USER, TRACK_ID)).thenReturn(true, false);

        service.recordPlay(USER, TRACK_ID, 60);
        service.recordPlay(USER, TRACK_ID, 60);

        verify(playHistoryRepository, times(1)).save(any(PlayHistory.class));
        verify(playCounter, times(1)).increment(TRACK_ID);
    }

    @Test
    void playingAnUnpublishedTrackIsNotFound() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            stubTrack(status);

            assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.recordPlay(USER, TRACK_ID, 60));
        }
        verifyNoInteractions(playHistoryRepository, playCounter);
    }

    @Test
    void playingAnUnknownOrDeletedTrackIsNotFound() {
        when(trackRepository.findByIdAndIsDeleted(anyLong(), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.recordPlay(USER, 999L, 60));
    }

    @Test
    void whenRedisIsDownNothingIsCountedAndNothingFails() {
        stubTrack(ContentStatus.PUBLISHED);
        when(playCounter.markFirstPlayInWindow(anyLong(), anyLong())).thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> service.recordPlay(USER, TRACK_ID, 60));

        verify(playHistoryRepository, never()).save(any());
        verify(playCounter, never()).increment(anyLong());
    }

    @Test
    void whenTheCounterIncrementFailsTheHistoryIsStillKeptAndNothingFails() {
        stubTrack(ContentStatus.PUBLISHED);
        doThrow(new RuntimeException("redis down")).when(playCounter).increment(TRACK_ID);

        assertDoesNotThrow(() -> service.recordPlay(USER, TRACK_ID, 60));

        verify(playHistoryRepository).save(any(PlayHistory.class));
    }

    @Test
    void aFailingHistoryInsertIsNotHidden() {
        stubTrack(ContentStatus.PUBLISHED);
        when(playHistoryRepository.save(any(PlayHistory.class))).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, () -> service.recordPlay(USER, TRACK_ID, 60));
        verify(playCounter, never()).increment(anyLong());   // a play that was not recorded is not counted
    }

    // ------------------------------------------------------------------ history

    private PlayHistory row(long id, long trackId) {
        PlayHistory h = new PlayHistory(USER, trackId);
        h.setId(id);
        return h;
    }

    private void stubTracks(Track... tracks) {
        when(trackRepository.findByIdInAndIsDeleted(anyCollection(), anyInt())).thenReturn(List.of(tracks));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<List<Track>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    private List<Long> builtIds() {
        ArgumentCaptor<List<Track>> built = listCaptor();
        verify(trackService).toResponses(built.capture(), eq(USER));
        return built.getValue().stream().map(Track::getId).toList();
    }

    @Test
    void historyOfANewUserIsEmpty() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        CursorPage<TrackResponse> page = service.history(USER, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verifyNoInteractions(trackRepository);
    }

    @Test
    void historyIsNewestFirstAndPagedByTheHistoryRowId() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(eq(USER), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(List.of(row(9, 11L), row(8, 12L), row(7, 13L)));   // size 2 -> 3 rows read
        stubTracks(TestData.publishedTrack(11L, ARTIST_ID), TestData.publishedTrack(12L, ARTIST_ID), TestData.publishedTrack(13L, ARTIST_ID));

        CursorPage<TrackResponse> page = service.history(USER, null, 2);

        assertEquals(8L, page.nextCursor());   // id of the last history row RETURNED
        assertEquals(List.of(11L, 12L), builtIds());
    }

    @Test
    void historyLastPageHasNoCursor() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(eq(USER), eq(8L), any(Pageable.class)))
                .thenReturn(List.of(row(7, 13L)));
        stubTracks(TestData.publishedTrack(13L, ARTIST_ID));

        assertNull(service.history(USER, 8L, 2).nextCursor());
    }

    @Test
    void historyLeavesOutTracksThatAreNoLongerPublished() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(row(5, 11L), row(4, 12L), row(3, 13L), row(2, 14L)));
        stubTracks(TestData.publishedTrack(11L, ARTIST_ID),
                TestData.track(12L, ARTIST_ID, ContentStatus.HIDDEN),
                TestData.track(13L, ARTIST_ID, ContentStatus.TAKEN_DOWN),
                TestData.track(14L, ARTIST_ID, ContentStatus.DRAFT));

        service.history(USER, null, 20);

        assertEquals(List.of(11L), builtIds());
    }

    @Test
    void historyLeavesOutDeletedTracks() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(row(5, 11L), row(4, 12L)));
        stubTracks(TestData.publishedTrack(12L, ARTIST_ID));   // 11 is not returned any more

        service.history(USER, null, 20);

        assertEquals(List.of(12L), builtIds());
    }

    @Test
    void historyShowsTheSameTrackPlayedTwiceInARowOnce() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(row(4, 11L), row(3, 11L), row(2, 12L)));
        stubTracks(TestData.publishedTrack(11L, ARTIST_ID), TestData.publishedTrack(12L, ARTIST_ID));

        service.history(USER, null, 20);

        assertEquals(List.of(11L, 12L), builtIds());
    }

    @Test
    void historyKeepsATrackThatWasPlayedAgainAfterAnotherOne() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(row(4, 11L), row(3, 12L), row(2, 11L)));
        stubTracks(TestData.publishedTrack(11L, ARTIST_ID), TestData.publishedTrack(12L, ARTIST_ID));

        service.history(USER, null, 20);

        assertEquals(List.of(11L, 12L, 11L), builtIds());
    }

    @Test
    void historyCursorStillMovesWhenEveryTrackOfThePageWasFilteredOut() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(row(5, 11L), row(4, 12L), row(3, 13L)));
        stubTracks(TestData.track(11L, ARTIST_ID, ContentStatus.HIDDEN), TestData.track(12L, ARTIST_ID, ContentStatus.HIDDEN));

        CursorPage<TrackResponse> page = service.history(USER, null, 2);

        assertTrue(page.items().isEmpty());
        assertEquals(4L, page.nextCursor());
    }

    @Test
    void historyLoadsTheTracksOfAPageWithOneQuery() {
        List<PlayHistory> rows = new ArrayList<>();
        for (long i = 10; i > 0; i--) {
            rows.add(row(i, 100 + i));
        }
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(rows);
        stubTracks();

        service.history(USER, null, 20);

        verify(trackRepository, times(1)).findByIdInAndIsDeleted(anyCollection(), anyInt());
        verify(trackRepository, never()).findByIdAndIsDeleted(anyLong(), anyInt());
    }

    @Test
    void historyClampsTheSize() {
        when(playHistoryRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        service.history(USER, null, 5000);
        service.history(USER, null, 0);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(playHistoryRepository, times(2)).findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), pageable.capture());
        assertEquals(51, pageable.getAllValues().get(0).getPageSize());
        assertEquals(2, pageable.getAllValues().get(1).getPageSize());
    }
}

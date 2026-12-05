package com.bit_rhythm.content_service.library;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.album.AlbumService;
import com.bit_rhythm.content_service.album.dto.AlbumResponse;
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
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.Set;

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
class LibraryServiceTest {

    private static final long USER = 1L;
    private static final long TRACK_ID = 500L;
    private static final long ALBUM_ID = 300L;
    private static final long ARTIST_ID = 10L;

    @Mock TrackLikeRepository trackLikeRepository;
    @Mock SavedAlbumRepository savedAlbumRepository;
    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock TrackService trackService;
    @Mock AlbumService albumService;

    LibraryService service;

    @BeforeEach
    void setUp() {
        service = new LibraryService(trackLikeRepository, savedAlbumRepository, trackRepository, albumRepository,
                trackService, albumService, TestData.transactionTemplate(), TestData.properties());
        when(trackService.toResponses(anyList(), any())).thenReturn(List.of());
        when(albumService.toResponses(anyList(), any())).thenReturn(List.of());
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private void stubTrack(ContentStatus status) {
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(TestData.track(TRACK_ID, ARTIST_ID, status)));
    }

    private void stubAlbum(ContentStatus status) {
        when(albumRepository.findById(ALBUM_ID)).thenReturn(Optional.of(TestData.album(ALBUM_ID, ARTIST_ID, status)));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> ArgumentCaptor<List<T>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    private static TrackLike like(long id, long trackId) {
        TrackLike like = new TrackLike(USER, trackId);
        like.setId(id);
        return like;
    }

    private static SavedAlbum saved(long id, long albumId) {
        SavedAlbum saved = new SavedAlbum(USER, albumId);
        saved.setId(id);
        return saved;
    }

    // ------------------------------------------------------------------ likeTrack

    @Test
    void likeInsertsTheRowAndTheCounterInOneTransaction() {
        stubTrack(ContentStatus.PUBLISHED);
        when(trackLikeRepository.existsByUserIdAndTrackId(USER, TRACK_ID)).thenReturn(false);

        service.likeTrack(USER, TRACK_ID);

        ArgumentCaptor<TrackLike> saved = ArgumentCaptor.forClass(TrackLike.class);
        InOrder order = inOrder(trackLikeRepository, trackRepository);
        order.verify(trackLikeRepository).saveAndFlush(saved.capture());   // the duplicate would fail here, before the counter
        order.verify(trackRepository).addLikes(TRACK_ID, 1);
        assertEquals(USER, saved.getValue().getUserId());
        assertEquals(TRACK_ID, saved.getValue().getTrackId());
    }

    @Test
    void likingTwiceCountsOnce() {
        stubTrack(ContentStatus.PUBLISHED);
        when(trackLikeRepository.existsByUserIdAndTrackId(USER, TRACK_ID)).thenReturn(false, true);

        service.likeTrack(USER, TRACK_ID);
        service.likeTrack(USER, TRACK_ID);

        verify(trackLikeRepository, times(1)).saveAndFlush(any(TrackLike.class));
        verify(trackRepository, times(1)).addLikes(TRACK_ID, 1);
    }

    @Test
    void aConcurrentDuplicateLikeIsIgnoredAndDoesNotCount() {
        stubTrack(ContentStatus.PUBLISHED);
        when(trackLikeRepository.existsByUserIdAndTrackId(USER, TRACK_ID)).thenReturn(false);
        when(trackLikeRepository.saveAndFlush(any(TrackLike.class))).thenThrow(new DataIntegrityViolationException("uk_track_like"));

        assertDoesNotThrow(() -> service.likeTrack(USER, TRACK_ID));

        verify(trackRepository, never()).addLikes(anyLong(), anyLong());
    }

    @Test
    void likingAnUnpublishedTrackIsNotFound() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            stubTrack(status);

            assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.likeTrack(USER, TRACK_ID));
        }
        verify(trackLikeRepository, never()).saveAndFlush(any());
        verify(trackRepository, never()).addLikes(anyLong(), anyLong());
    }

    @Test
    void likingAnUnknownTrackIsNotFound() {
        when(trackRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.likeTrack(USER, 404L));
    }

    @Test
    void aFailureThatIsNotADuplicateIsNotHidden() {
        stubTrack(ContentStatus.PUBLISHED);
        when(trackLikeRepository.saveAndFlush(any(TrackLike.class))).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, () -> service.likeTrack(USER, TRACK_ID));
    }

    // ------------------------------------------------------------------ unlikeTrack

    @Test
    void unlikeCorrectsTheCounterOnlyWhenARowWasDeleted() {
        when(trackLikeRepository.deletePair(USER, TRACK_ID)).thenReturn(1);

        service.unlikeTrack(USER, TRACK_ID);

        verify(trackRepository).addLikes(TRACK_ID, -1);
    }

    @Test
    void unlikingATrackThatWasNotLikedIsANoOp() {
        when(trackLikeRepository.deletePair(USER, TRACK_ID)).thenReturn(0);

        assertDoesNotThrow(() -> service.unlikeTrack(USER, TRACK_ID));

        verify(trackRepository, never()).addLikes(anyLong(), anyLong());
    }

    @Test
    void unlikeWorksEvenWhenTheTrackIsNoLongerPublished() {
        stubTrack(ContentStatus.TAKEN_DOWN);
        when(trackLikeRepository.deletePair(USER, TRACK_ID)).thenReturn(1);

        assertDoesNotThrow(() -> service.unlikeTrack(USER, TRACK_ID));

        verify(trackRepository).addLikes(TRACK_ID, -1);
        verify(trackRepository, never()).findById(anyLong());   // no visibility check on the way out
    }

    // ------------------------------------------------------------------ likedTracks

    @Test
    void likedTracksPageUsesTheLikeIdAsTheCursor() {
        when(trackLikeRepository.findByUserIdAndIdLessThanOrderByIdDesc(eq(USER), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(List.of(like(90, 11L), like(80, 12L), like(70, 13L)));   // size 2 -> 3 rows read
        when(trackRepository.findByIdInAndIsDeleted(anyCollection(), anyInt()))
                .thenReturn(List.of(TestData.publishedTrack(12L, ARTIST_ID), TestData.publishedTrack(11L, ARTIST_ID), TestData.publishedTrack(13L, ARTIST_ID)));

        CursorPage<TrackResponse> page = service.likedTracks(USER, null, 2);

        assertEquals(80L, page.nextCursor());   // id of the LIKE row, not of the track
        ArgumentCaptor<List<Track>> built = listCaptor();
        verify(trackService).toResponses(built.capture(), eq(USER));
        assertEquals(List.of(11L, 12L), built.getValue().stream().map(Track::getId).toList());   // most recently liked first
    }

    @Test
    void likedTracksLastPageHasNoCursor() {
        when(trackLikeRepository.findByUserIdAndIdLessThanOrderByIdDesc(eq(USER), eq(80L), any(Pageable.class)))
                .thenReturn(List.of(like(70, 13L)));
        when(trackRepository.findByIdInAndIsDeleted(anyCollection(), anyInt())).thenReturn(List.of(TestData.publishedTrack(13L, ARTIST_ID)));

        assertNull(service.likedTracks(USER, 80L, 2).nextCursor());
    }

    @Test
    void likedTracksOfAUserWithoutLikesIsEmptyAndLoadsNoTracks() {
        when(trackLikeRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        CursorPage<TrackResponse> page = service.likedTracks(USER, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verifyNoInteractions(trackRepository);
    }

    @Test
    void likedTracksLeavesOutTracksThatAreNotPublishedAnymoreButTheCursorMovesOn() {
        when(trackLikeRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(like(90, 11L), like(80, 12L), like(70, 13L)));
        when(trackRepository.findByIdInAndIsDeleted(anyCollection(), anyInt())).thenReturn(List.of(
                TestData.track(11L, ARTIST_ID, ContentStatus.HIDDEN),
                TestData.track(12L, ARTIST_ID, ContentStatus.TAKEN_DOWN)));   // 13 is deleted

        CursorPage<TrackResponse> page = service.likedTracks(USER, null, 2);

        ArgumentCaptor<List<Track>> built = listCaptor();
        verify(trackService).toResponses(built.capture(), eq(USER));
        assertTrue(built.getValue().isEmpty());
        assertEquals(80L, page.nextCursor());
    }

    @Test
    void likedTracksClampsTheSize() {
        when(trackLikeRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        service.likedTracks(USER, null, 10_000);
        service.likedTracks(USER, null, -1);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(trackLikeRepository, times(2)).findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), pageable.capture());
        assertEquals(51, pageable.getAllValues().get(0).getPageSize());
        assertEquals(2, pageable.getAllValues().get(1).getPageSize());
    }

    // ------------------------------------------------------------------ likedAmong / savedAmong

    @Test
    void likedAmongReturnsTheLikedIdsOnly() {
        when(trackLikeRepository.findByUserIdAndTrackIdIn(eq(USER), anyCollection())).thenReturn(List.of(like(1, 11L), like(2, 13L)));

        assertEquals(Set.of(11L, 13L), service.likedAmong(USER, List.of(11L, 12L, 13L)));
    }

    @Test
    void likedAmongEdgeCasesAreEmptyWithoutAQuery() {
        assertTrue(service.likedAmong(null, List.of(1L)).isEmpty());
        assertTrue(service.likedAmong(USER, null).isEmpty());
        assertTrue(service.likedAmong(USER, List.of()).isEmpty());
        verifyNoInteractions(trackLikeRepository);
    }

    @Test
    void savedAmongReturnsTheSavedIdsOnly() {
        when(savedAlbumRepository.findByUserIdAndAlbumIdIn(eq(USER), anyCollection())).thenReturn(List.of(saved(1, 3L)));

        assertEquals(Set.of(3L), service.savedAmong(USER, List.of(3L, 4L)));
    }

    @Test
    void savedAmongEdgeCasesAreEmptyWithoutAQuery() {
        assertTrue(service.savedAmong(null, List.of(1L)).isEmpty());
        assertTrue(service.savedAmong(USER, null).isEmpty());
        assertTrue(service.savedAmong(USER, List.of()).isEmpty());
        verifyNoInteractions(savedAlbumRepository);
    }

    // ------------------------------------------------------------------ albums

    @Test
    void savingAnAlbumStoresIt() {
        stubAlbum(ContentStatus.PUBLISHED);
        when(savedAlbumRepository.existsByUserIdAndAlbumId(USER, ALBUM_ID)).thenReturn(false);

        service.saveAlbum(USER, ALBUM_ID);

        ArgumentCaptor<SavedAlbum> saved = ArgumentCaptor.forClass(SavedAlbum.class);
        verify(savedAlbumRepository).saveAndFlush(saved.capture());
        assertEquals(USER, saved.getValue().getUserId());
        assertEquals(ALBUM_ID, saved.getValue().getAlbumId());
    }

    @Test
    void savedAlbumsAreIdempotent() {
        stubAlbum(ContentStatus.PUBLISHED);
        when(savedAlbumRepository.existsByUserIdAndAlbumId(USER, ALBUM_ID)).thenReturn(true);

        service.saveAlbum(USER, ALBUM_ID);

        verify(savedAlbumRepository, never()).saveAndFlush(any());
    }

    @Test
    void aConcurrentDuplicateSaveIsIgnored() {
        stubAlbum(ContentStatus.PUBLISHED);
        when(savedAlbumRepository.saveAndFlush(any(SavedAlbum.class))).thenThrow(new DataIntegrityViolationException("uk_saved_album"));

        assertDoesNotThrow(() -> service.saveAlbum(USER, ALBUM_ID));
    }

    @Test
    void savingAnUnpublishedOrUnknownAlbumIsNotFound() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            stubAlbum(status);

            assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.saveAlbum(USER, ALBUM_ID));
        }
        when(albumRepository.findById(404L)).thenReturn(Optional.empty());
        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.saveAlbum(USER, 404L));
        verify(savedAlbumRepository, never()).saveAndFlush(any());
    }

    @Test
    void unsavingDeletesThePairAndIsIdempotent() {
        when(savedAlbumRepository.deletePair(USER, ALBUM_ID)).thenReturn(1, 0);

        service.unsaveAlbum(USER, ALBUM_ID);
        assertDoesNotThrow(() -> service.unsaveAlbum(USER, ALBUM_ID));

        verify(savedAlbumRepository, times(2)).deletePair(USER, ALBUM_ID);
    }

    @Test
    void unsavingWorksEvenWhenTheAlbumIsNoLongerPublished() {
        stubAlbum(ContentStatus.TAKEN_DOWN);

        assertDoesNotThrow(() -> service.unsaveAlbum(USER, ALBUM_ID));
        verify(albumRepository, never()).findById(anyLong());
    }

    @Test
    void savedAlbumsPageUsesTheSavedRowIdAsTheCursorAndKeepsTheOrder() {
        when(savedAlbumRepository.findByUserIdAndIdLessThanOrderByIdDesc(eq(USER), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(List.of(saved(9, 31L), saved(8, 32L), saved(7, 33L)));
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(
                TestData.album(32L, ARTIST_ID, ContentStatus.PUBLISHED), TestData.album(31L, ARTIST_ID, ContentStatus.PUBLISHED)));

        CursorPage<AlbumResponse> page = service.savedAlbums(USER, null, 2);

        assertEquals(8L, page.nextCursor());
        ArgumentCaptor<List<Album>> built = listCaptor();
        verify(albumService).toResponses(built.capture(), eq(USER));
        assertEquals(List.of(31L, 32L), built.getValue().stream().map(Album::getId).toList());
    }

    @Test
    void savedAlbumsLeavesOutAlbumsThatAreNotPublishedOrMissing() {
        when(savedAlbumRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class)))
                .thenReturn(List.of(saved(9, 31L), saved(8, 32L), saved(7, 33L)));
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(
                TestData.album(31L, ARTIST_ID, ContentStatus.HIDDEN), TestData.album(32L, ARTIST_ID, ContentStatus.PUBLISHED)));   // 33 missing

        service.savedAlbums(USER, null, 20);

        ArgumentCaptor<List<Album>> built = listCaptor();
        verify(albumService).toResponses(built.capture(), eq(USER));
        assertEquals(List.of(32L), built.getValue().stream().map(Album::getId).toList());
    }

    @Test
    void savedAlbumsOfAUserWithNoneIsEmptyAndLoadsNoAlbums() {
        when(savedAlbumRepository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        CursorPage<AlbumResponse> page = service.savedAlbums(USER, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verifyNoInteractions(albumRepository);
    }

    @Test
    void savedAlbumsLastPageHasNoCursor() {
        when(savedAlbumRepository.findByUserIdAndIdLessThanOrderByIdDesc(eq(USER), eq(8L), any(Pageable.class)))
                .thenReturn(List.of(saved(7, 33L)));
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.album(33L, ARTIST_ID, ContentStatus.PUBLISHED)));

        assertNull(service.savedAlbums(USER, 8L, 2).nextCursor());
    }
}

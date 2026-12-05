package com.bit_rhythm.content_service.track;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.block.BlockRepository;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.genre.Genre;
import com.bit_rhythm.content_service.genre.GenreRepository;
import com.bit_rhythm.content_service.library.TrackLikeRepository;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.support.TestData;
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
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TrackServiceTest {

    private static final long VIEWER = 1L;
    private static final long OWNER_USER = 42L;
    private static final long ARTIST_ID = 10L;

    @Mock TrackRepository trackRepository;
    @Mock BlockRepository blockRepository;
    @Mock ArtistRepository artistRepository;
    @Mock AlbumRepository albumRepository;
    @Mock GenreRepository genreRepository;
    @Mock TrackLikeRepository trackLikeRepository;
    @Mock StorageClient storageClient;

    TrackService service;

    @BeforeEach
    void setUp() {
        service = new TrackService(trackRepository, blockRepository, artistRepository, albumRepository, genreRepository,
                trackLikeRepository, storageClient, TestData.properties());
        when(artistRepository.findById(ARTIST_ID)).thenReturn(Optional.of(TestData.artist(ARTIST_ID, OWNER_USER)));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(ARTIST_ID, OWNER_USER)));
        when(trackLikeRepository.findLikedTrackIds(any(), anyCollection())).thenReturn(Set.of());
        when(storageClient.publicUrl(anyString(), anyString())).thenAnswer(i -> "http://public/" + i.getArgument(1));
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private void stubTrack(Track track) {
        when(trackRepository.findByIdAndIsDeleted(eq(track.getId()), anyInt())).thenReturn(Optional.of(track));
    }

    private static List<Track> tracks(long... ids) {
        List<Track> list = new ArrayList<>();
        for (long id : ids) {
            list.add(TestData.publishedTrack(id, ARTIST_ID));
        }
        return list;
    }

    // ------------------------------------------------------------------ get

    @Test
    void getPublishedTrackReturnsItsResponse() {
        stubTrack(TestData.publishedTrack(1, ARTIST_ID));

        TrackResponse response = service.get(1L, VIEWER);

        assertEquals(1L, response.id());
        assertEquals("Track 1", response.title());
        assertEquals("Artist 10", response.artistName());
        assertEquals(180, response.durationSeconds());
        assertEquals(ContentStatus.PUBLISHED, response.status());
    }

    @Test
    void getUnknownOrDeletedTrackIsNotFound() {
        when(trackRepository.findByIdAndIsDeleted(eq(9L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(9L, VIEWER));
    }

    @Test
    void getDraftOfSomebodyElseIsNotFound() {
        stubTrack(TestData.track(1, ARTIST_ID, ContentStatus.DRAFT));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    @Test
    void getHiddenAndTakenDownTracksOfSomebodyElseAreNotFound() {
        stubTrack(TestData.track(1, ARTIST_ID, ContentStatus.HIDDEN));
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(1L, VIEWER));

        stubTrack(TestData.track(1, ARTIST_ID, ContentStatus.TAKEN_DOWN));
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    @Test
    void ownerSeesTheirOwnDraftAndTakenDownTrack() {
        stubTrack(TestData.track(1, ARTIST_ID, ContentStatus.DRAFT));
        assertEquals(ContentStatus.DRAFT, service.get(1L, OWNER_USER).status());

        stubTrack(TestData.track(1, ARTIST_ID, ContentStatus.TAKEN_DOWN));
        assertEquals(ContentStatus.TAKEN_DOWN, service.get(1L, OWNER_USER).status());
    }

    @Test
    void getTrackOfAnArtistWhoBlockedTheViewerIsNotFound() {
        stubTrack(TestData.publishedTrack(1, ARTIST_ID));
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    @Test
    void getTrackWhoseArtistRowIsMissingIsVisibleWhenPublished() {
        stubTrack(TestData.publishedTrack(1, 555L));
        when(artistRepository.findById(555L)).thenReturn(Optional.empty());
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of());

        TrackResponse response = service.get(1L, VIEWER);

        assertEquals(1L, response.id());
        assertNull(response.artistName());
        verifyNoInteractions(blockRepository);
    }

    @Test
    void getMarksTheTrackAsLikedForTheViewer() {
        stubTrack(TestData.publishedTrack(1, ARTIST_ID));
        when(trackLikeRepository.findLikedTrackIds(eq(VIEWER), anyCollection())).thenReturn(Set.of(1L));

        assertTrue(service.get(1L, VIEWER).liked());
    }

    // ------------------------------------------------------------------ listNew

    @Test
    void listNewWithoutGenreUsesTheAllGenresQueryAndMaxLongCursor() {
        when(trackRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(tracks(5, 4));

        CursorPage<TrackResponse> page = service.listNew(null, null, 20, VIEWER);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(trackRepository).findByStatusAndIdLessThanExcludingBlockedViewer(
                eq(ContentStatus.PUBLISHED), eq(Long.MAX_VALUE), eq(VIEWER), pageable.capture());
        assertEquals(21, pageable.getValue().getPageSize());
        verify(trackRepository, never()).findByStatusAndGenreIdAndIdLessThanExcludingBlockedViewer(any(), any(), any(), any(), any());
        assertEquals(2, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void listNewWithAGenreUsesTheGenreQuery() {
        when(trackRepository.findByStatusAndGenreIdAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), anyLong(), any()))
                .thenReturn(tracks(5));

        CursorPage<TrackResponse> page = service.listNew(3L, 100L, 20, VIEWER);

        verify(trackRepository).findByStatusAndGenreIdAndIdLessThanExcludingBlockedViewer(
                eq(ContentStatus.PUBLISHED), eq(3L), eq(100L), eq(VIEWER), any());
        verify(trackRepository, never()).findByStatusAndIdLessThanExcludingBlockedViewer(any(), any(), any(), any());
        assertEquals(1, page.items().size());
    }

    @Test
    void listNewWithAnExtraRowReturnsANextCursorAndDropsTheExtraRow() {
        when(trackRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(tracks(9, 8, 7));

        CursorPage<TrackResponse> page = service.listNew(null, null, 2, VIEWER);

        assertEquals(List.of(9L, 8L), page.items().stream().map(TrackResponse::id).toList());
        assertEquals(8L, page.nextCursor());
    }

    @Test
    void listNewWithExactlyTheRequestedSizeHasNoNextCursor() {
        when(trackRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(tracks(9, 8));

        CursorPage<TrackResponse> page = service.listNew(null, null, 2, VIEWER);

        assertEquals(2, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void listNewWithNoRowsIsAnEmptyPageAndNeverBuildsResponses() {
        when(trackRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(List.of());

        CursorPage<TrackResponse> page = service.listNew(null, null, 20, VIEWER);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verifyNoInteractions(artistRepository, albumRepository, genreRepository, trackLikeRepository);
    }

    @Test
    void listNewClampsTheSize() {
        when(trackRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(List.of());
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);

        service.listNew(null, null, 0, VIEWER);
        service.listNew(null, null, -1, VIEWER);
        service.listNew(null, null, 1000, VIEWER);

        verify(trackRepository, times(3)).findByStatusAndIdLessThanExcludingBlockedViewer(
                any(), anyLong(), anyLong(), pageable.capture());
        assertEquals(2, pageable.getAllValues().get(0).getPageSize());
        assertEquals(2, pageable.getAllValues().get(1).getPageSize());
        assertEquals(51, pageable.getAllValues().get(2).getPageSize());
    }

    // ------------------------------------------------------------------ listByArtist

    @Test
    void listByArtistReturnsThePublishedTracksOfTheArtist() {
        when(trackRepository.findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(anyLong(), any(), anyLong(), any()))
                .thenReturn(tracks(3, 2, 1));

        CursorPage<TrackResponse> page = service.listByArtist(ARTIST_ID, null, 2, VIEWER);

        verify(trackRepository).findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(
                eq(ARTIST_ID), eq(ContentStatus.PUBLISHED), eq(Long.MAX_VALUE), any());
        assertEquals(List.of(3L, 2L), page.items().stream().map(TrackResponse::id).toList());
        assertEquals(2L, page.nextCursor());
    }

    @Test
    void listByUnknownArtistIsArtistNotFound() {
        when(artistRepository.findById(99L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ARTIST_NOT_FOUND, () -> service.listByArtist(99L, null, 20, VIEWER));
    }

    @Test
    void listByArtistWhoBlockedTheViewerIsArtistNotFound() {
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertCode(ContentErrorCode.ARTIST_NOT_FOUND, () -> service.listByArtist(ARTIST_ID, null, 20, VIEWER));
        verify(trackRepository, never()).findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(any(), any(), any(), any());
    }

    // ------------------------------------------------------------------ listByAlbum

    private void stubAlbum(Album album) {
        when(albumRepository.findByIdAndIsDeleted(eq(album.getId()), anyInt())).thenReturn(Optional.of(album));
    }

    @Test
    void listByAlbumReturnsThePublishedTracksInTheOrderOfTheRepository() {
        stubAlbum(TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED));
        when(trackRepository.findByAlbumIdAndStatusOrderByTrackNumberAscIdAsc(7L, ContentStatus.PUBLISHED))
                .thenReturn(tracks(30, 10, 20));

        List<TrackResponse> result = service.listByAlbum(7L, VIEWER);

        assertEquals(List.of(30L, 10L, 20L), result.stream().map(TrackResponse::id).toList());
    }

    @Test
    void listByAlbumOfAnUnknownAlbumIsAlbumNotFound() {
        when(albumRepository.findByIdAndIsDeleted(eq(9L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.listByAlbum(9L, VIEWER));
    }

    @Test
    void listByAlbumDraftOfSomebodyElseIsAlbumNotFound() {
        stubAlbum(TestData.album(7, ARTIST_ID, ContentStatus.DRAFT));

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.listByAlbum(7L, VIEWER));
    }

    @Test
    void listByAlbumDraftIsVisibleToItsOwner() {
        stubAlbum(TestData.album(7, ARTIST_ID, ContentStatus.DRAFT));
        when(trackRepository.findByAlbumIdAndStatusOrderByTrackNumberAscIdAsc(7L, ContentStatus.PUBLISHED))
                .thenReturn(tracks(1));

        assertEquals(1, service.listByAlbum(7L, OWNER_USER).size());
    }

    @Test
    void listByAlbumOfABlockedArtistIsAlbumNotFound() {
        stubAlbum(TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED));
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.listByAlbum(7L, VIEWER));
    }

    @Test
    void listByAlbumWithoutPublishedTracksIsEmpty() {
        stubAlbum(TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED));
        when(trackRepository.findByAlbumIdAndStatusOrderByTrackNumberAscIdAsc(7L, ContentStatus.PUBLISHED))
                .thenReturn(List.of());

        assertTrue(service.listByAlbum(7L, VIEWER).isEmpty());
    }

    // ------------------------------------------------------------------ findVisible

    @Test
    void findVisibleReturnsThePublishedTrackEntity() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        stubTrack(track);

        assertSame(track, service.findVisible(1L, VIEWER));
    }

    @Test
    void findVisibleOfAnUnknownTrackIsNotFound() {
        when(trackRepository.findByIdAndIsDeleted(eq(9L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.findVisible(9L, VIEWER));
    }

    @Test
    void findVisibleDraftOfSomebodyElseIsNotFoundButTheOwnerSeesIt() {
        Track draft = TestData.track(1, ARTIST_ID, ContentStatus.DRAFT);
        stubTrack(draft);

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.findVisible(1L, VIEWER));
        assertSame(draft, service.findVisible(1L, OWNER_USER));
    }

    @Test
    void findVisibleOfABlockedArtistIsNotFound() {
        stubTrack(TestData.publishedTrack(1, ARTIST_ID));
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.findVisible(1L, VIEWER));
    }

    // ------------------------------------------------------------------ toResponses

    @Test
    void toResponsesOfNullOrEmptyIsEmptyWithoutHittingAnyRepository() {
        assertTrue(service.toResponses(null, VIEWER).isEmpty());
        assertTrue(service.toResponses(List.of(), VIEWER).isEmpty());

        verifyNoInteractions(artistRepository, albumRepository, genreRepository, trackLikeRepository, storageClient);
    }

    @Test
    void toResponsesPreservesTheOrderOfTheInput() {
        List<TrackResponse> result = service.toResponses(tracks(3, 9, 5), VIEWER);

        assertEquals(List.of(3L, 9L, 5L), result.stream().map(TrackResponse::id).toList());
    }

    @Test
    void toResponsesUsesOneQueryPerRepositoryForTheWholePage() {
        List<Track> input = tracks(1, 2, 3);
        input.forEach(t -> { t.setAlbumId(7L); t.setGenreId(2L); });
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED)));
        when(genreRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.genre(2, "Rock")));

        service.toResponses(input, VIEWER);

        verify(artistRepository, times(1)).findByIdIn(anyCollection());
        verify(albumRepository, times(1)).findByIdIn(anyCollection());
        verify(genreRepository, times(1)).findByIdIn(anyCollection());
        verify(trackLikeRepository, times(1)).findLikedTrackIds(eq(VIEWER), anyCollection());
        verify(artistRepository, never()).findById(anyLong());
    }

    @Test
    void toResponsesFillsAlbumTitleAndGenreName() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        track.setAlbumId(7L);
        track.setGenreId(2L);
        track.setTrackNumber(4);
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED)));
        when(genreRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.genre(2, "Rock")));

        TrackResponse response = service.toResponses(List.of(track), VIEWER).getFirst();

        assertEquals("Album 7", response.albumTitle());
        assertEquals("Rock", response.genre());
        assertEquals(7L, response.albumId());
        assertEquals(4, response.trackNumber());
    }

    @Test
    void toResponsesWithoutAlbumAndGenreSkipsThoseQueriesAndHasNullNames() {
        TrackResponse response = service.toResponses(tracks(1), VIEWER).getFirst();

        assertNull(response.albumTitle());
        assertNull(response.genre());
        verifyNoInteractions(albumRepository, genreRepository);
    }

    @Test
    void trackCoverWinsOverTheAlbumCover() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        track.setAlbumId(7L);
        track.setCoverKey("covers/42/track.jpg");
        Album album = TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED);
        album.setCoverKey("covers/42/album.jpg");
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(album));

        TrackResponse response = service.toResponses(List.of(track), VIEWER).getFirst();

        assertEquals("http://public/covers/42/track.jpg", response.coverUrl());
        verify(storageClient).publicUrl(TestData.COVER_BUCKET, "covers/42/track.jpg");
    }

    @Test
    void albumCoverIsTheFallbackWhenTheTrackHasNone() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        track.setAlbumId(7L);
        Album album = TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED);
        album.setCoverKey("covers/42/album.jpg");
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(album));

        assertEquals("http://public/covers/42/album.jpg", service.toResponses(List.of(track), VIEWER).getFirst().coverUrl());
    }

    @Test
    void coverUrlIsNullWhenNeitherTrackNorAlbumHasACover() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        track.setAlbumId(7L);
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.album(7, ARTIST_ID, ContentStatus.PUBLISHED)));

        assertNull(service.toResponses(List.of(track), VIEWER).getFirst().coverUrl());
        verify(storageClient, never()).publicUrl(anyString(), anyString());
    }

    @Test
    void toResponsesSetsTheLikedFlagOnlyOnLikedTracks() {
        when(trackLikeRepository.findLikedTrackIds(eq(VIEWER), anyCollection())).thenReturn(Set.of(2L));

        List<TrackResponse> result = service.toResponses(tracks(1, 2, 3), VIEWER);

        assertEquals(List.of(false, true, false), result.stream().map(TrackResponse::liked).toList());
    }

    @Test
    void toResponsesWhenTheAlbumRowIsMissingHasANullAlbumTitle() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        track.setAlbumId(777L);
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of());

        TrackResponse response = service.toResponses(List.of(track), VIEWER).getFirst();

        assertNull(response.albumTitle());
        assertNull(response.coverUrl());
    }

    // ------------------------------------------------------------------ block rules (the ARTIST blocks the VIEWER)

    @Test
    void aViewerWhoBlockedTheArtistStillSeesTheTrack() {
        // only the artist's block hides content; the viewer's own block of the artist is a social setting
        stubTrack(TestData.publishedTrack(1, ARTIST_ID));
        when(blockRepository.existsByBlockerIdAndBlockedId(VIEWER, OWNER_USER)).thenReturn(true);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(false);

        assertEquals(1L, service.get(1L, VIEWER).id());
    }

    @Test
    void isHiddenByBlockIsTrueOnlyWhenTheArtistBlockedTheViewer() {
        Track track = TestData.publishedTrack(1, ARTIST_ID);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertTrue(service.isHiddenByBlock(track, VIEWER));
        assertFalse(service.isHiddenByBlock(track, 77L));      // somebody the artist did not block
        assertFalse(service.isHiddenByBlock(track, OWNER_USER)); // the owner is never blocked from their own track
        assertFalse(service.isHiddenByBlock(track, null));       // admin
    }

    @Test
    void isHiddenByBlockIsFalseWhenTheArtistRowIsMissing() {
        Track orphan = TestData.publishedTrack(1, 555L);
        when(artistRepository.findById(555L)).thenReturn(Optional.empty());

        assertFalse(service.isHiddenByBlock(orphan, VIEWER));
    }

    @Test
    void toResponsesLeavesOutTracksOfArtistsWhoBlockedTheViewer() {
        Artist blocker = TestData.artist(ARTIST_ID, OWNER_USER);
        Artist friendly = TestData.artist(11L, 43L);
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(blocker, friendly));
        when(blockRepository.findBlockerIdsAmong(eq(VIEWER), anyCollection())).thenReturn(List.of(OWNER_USER));

        List<TrackResponse> result = service.toResponses(
                List.of(TestData.publishedTrack(1, ARTIST_ID), TestData.publishedTrack(2, 11L), TestData.publishedTrack(3, ARTIST_ID)), VIEWER);

        assertEquals(List.of(2L), result.stream().map(TrackResponse::id).toList());
    }

    @Test
    void toResponsesAskForTheBlocksOfThePageWithOneQuery() {
        when(blockRepository.findBlockerIdsAmong(eq(VIEWER), anyCollection())).thenReturn(List.of());

        service.toResponses(List.of(TestData.publishedTrack(1, ARTIST_ID), TestData.publishedTrack(2, ARTIST_ID)), VIEWER);

        verify(blockRepository, times(1)).findBlockerIdsAmong(eq(VIEWER), anyCollection());
        verify(blockRepository, never()).existsByBlockerIdAndBlockedId(any(), any());
    }

    @Test
    void whenEveryTrackIsHiddenNothingElseIsLoaded() {
        when(blockRepository.findBlockerIdsAmong(eq(VIEWER), anyCollection())).thenReturn(List.of(OWNER_USER));

        List<TrackResponse> result = service.toResponses(List.of(TestData.publishedTrack(1, ARTIST_ID)), VIEWER);

        assertTrue(result.isEmpty());
        verifyNoInteractions(albumRepository, genreRepository, trackLikeRepository);
    }

    @Test
    void toResponsesWithoutAViewerDoesNotFilterByBlock() {
        service.toResponses(List.of(TestData.publishedTrack(1, ARTIST_ID)), null);

        verifyNoInteractions(blockRepository);
    }

    @Test
    void toResponsesOfTheViewersOwnTracksDoesNotLookForBlocks() {
        service.toResponses(List.of(TestData.publishedTrack(1, ARTIST_ID)), OWNER_USER);

        verifyNoInteractions(blockRepository);
    }
}

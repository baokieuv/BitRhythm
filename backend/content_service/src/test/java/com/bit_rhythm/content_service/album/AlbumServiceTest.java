package com.bit_rhythm.content_service.album;

import com.bit_rhythm.content_service.album.dto.AlbumResponse;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.block.BlockRepository;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.library.SavedAlbum;
import com.bit_rhythm.content_service.library.SavedAlbumRepository;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.support.TestData;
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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlbumServiceTest {

    private static final long VIEWER = 1L;
    private static final long OWNER_USER = 42L;
    private static final long ARTIST_ID = 10L;

    @Mock AlbumRepository albumRepository;
    @Mock ArtistRepository artistRepository;
    @Mock BlockRepository blockRepository;
    @Mock SavedAlbumRepository savedAlbumRepository;
    @Mock StorageClient storageClient;

    AlbumService service;

    @BeforeEach
    void setUp() {
        service = new AlbumService(albumRepository, artistRepository, blockRepository, savedAlbumRepository,
                storageClient, TestData.properties());
        when(artistRepository.findById(ARTIST_ID)).thenReturn(Optional.of(TestData.artist(ARTIST_ID, OWNER_USER)));
        when(artistRepository.findByIdIn(anyCollection())).thenAnswer(i -> {
            List<Artist> found = new ArrayList<>();
            for (Object id : (java.util.Collection<?>) i.getArgument(0)) {
                if (((Long) id) == ARTIST_ID) {
                    found.add(TestData.artist(ARTIST_ID, OWNER_USER));
                }
            }
            return found;
        });
        when(storageClient.publicUrl(anyString(), anyString())).thenAnswer(i -> "http://public/" + i.getArgument(1));
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private void stubAlbum(Album album) {
        when(albumRepository.findByIdAndIsDeleted(eq(album.getId()), anyInt())).thenReturn(Optional.of(album));
    }

    // ------------------------------------------------------------------ get

    @Test
    void getPublishedAlbumReturnsItWithArtistNameAndCover() {
        Album album = TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED);
        album.setCoverKey("covers/42/c.jpg");
        stubAlbum(album);

        AlbumResponse response = service.get(1L, VIEWER);

        assertEquals(1L, response.id());
        assertEquals("Artist 10", response.artistName());
        assertEquals("Album 1", response.title());
        assertEquals("http://public/covers/42/c.jpg", response.coverUrl());
        assertEquals(ContentStatus.PUBLISHED, response.status());
        assertFalse(response.saved());
    }

    @Test
    void getAlbumWithoutCoverHasNullCoverUrl() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED));

        assertNull(service.get(1L, VIEWER).coverUrl());
    }

    @Test
    void getUnknownAlbumIsNotFound() {
        when(albumRepository.findByIdAndIsDeleted(eq(9L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.get(9L, VIEWER));
    }

    @Test
    void getDraftOfSomebodyElseIsNotFound() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.DRAFT));

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    @Test
    void getHiddenAndTakenDownAlbumsOfSomebodyElseAreNotFound() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.HIDDEN));
        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.get(1L, VIEWER));

        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.TAKEN_DOWN));
        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    @Test
    void ownerSeesTheirOwnDraft() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.DRAFT));

        AlbumResponse response = service.get(1L, OWNER_USER);

        assertEquals(ContentStatus.DRAFT, response.status());
    }

    @Test
    void ownerSeesTheirOwnHiddenAlbumAndTheBlockCheckIsSkipped() {
        // the block check is skipped for the owner
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.HIDDEN));
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, OWNER_USER)).thenReturn(true);

        assertEquals(1L, service.get(1L, OWNER_USER).id());
    }

    @Test
    void getAlbumOfAnArtistWhoBlockedTheViewerIsNotFound() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED));
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    @Test
    void getWithoutAViewerSkipsTheBlockAndSavedChecks() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED));

        AlbumResponse response = service.get(1L, null);

        assertFalse(response.saved());
        verifyNoInteractions(blockRepository);
        verify(savedAlbumRepository, never()).existsByUserIdAndAlbumId(any(), any());
    }

    @Test
    void getMarksTheAlbumAsSavedWhenTheViewerSavedIt() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED));
        when(savedAlbumRepository.existsByUserIdAndAlbumId(VIEWER, 1L)).thenReturn(true);

        assertTrue(service.get(1L, VIEWER).saved());
    }

    @Test
    void getAlbumWhoseArtistIsMissingIsArtistNotFound() {
        stubAlbum(TestData.album(1, 777L, ContentStatus.PUBLISHED));
        when(artistRepository.findById(777L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ARTIST_NOT_FOUND, () -> service.get(1L, VIEWER));
    }

    // ------------------------------------------------------------------ listPublished

    private List<Album> albums(long... ids) {
        List<Album> list = new ArrayList<>();
        for (long id : ids) {
            list.add(TestData.album(id, ARTIST_ID, ContentStatus.PUBLISHED));
        }
        return list;
    }

    @Test
    void listPublishedFirstPageUsesMaxLongCursorAndAsksForOneExtraRow() {
        when(albumRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(albums(5, 4));

        CursorPage<AlbumResponse> page = service.listPublished(null, 20, VIEWER);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(albumRepository).findByStatusAndIdLessThanExcludingBlockedViewer(
                eq(ContentStatus.PUBLISHED), eq(Long.MAX_VALUE), eq(VIEWER), pageable.capture());
        assertEquals(21, pageable.getValue().getPageSize());
        assertEquals(0, pageable.getValue().getPageNumber());
        assertEquals(2, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void listPublishedWithAnExtraRowHasANextCursorAndDropsTheExtraRow() {
        when(albumRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(albums(9, 8, 7));

        CursorPage<AlbumResponse> page = service.listPublished(null, 2, VIEWER);

        assertEquals(List.of(9L, 8L), page.items().stream().map(AlbumResponse::id).toList());
        assertEquals(8L, page.nextCursor());
    }

    @Test
    void listPublishedPassesTheGivenCursor() {
        when(albumRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(List.of());

        CursorPage<AlbumResponse> page = service.listPublished(50L, 20, VIEWER);

        verify(albumRepository).findByStatusAndIdLessThanExcludingBlockedViewer(
                eq(ContentStatus.PUBLISHED), eq(50L), eq(VIEWER), any());
        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
    }

    @Test
    void listPublishedClampsTheSizeBetweenOneAndTheMaximum() {
        when(albumRepository.findByStatusAndIdLessThanExcludingBlockedViewer(any(), anyLong(), anyLong(), any()))
                .thenReturn(List.of());
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);

        service.listPublished(null, 0, VIEWER);
        service.listPublished(null, -5, VIEWER);
        service.listPublished(null, 1000, VIEWER);

        verify(albumRepository, times(3)).findByStatusAndIdLessThanExcludingBlockedViewer(
                any(), anyLong(), anyLong(), pageable.capture());
        assertEquals(2, pageable.getAllValues().get(0).getPageSize());    // 1 + 1
        assertEquals(2, pageable.getAllValues().get(1).getPageSize());
        assertEquals(51, pageable.getAllValues().get(2).getPageSize());   // 50 + 1
    }

    // ------------------------------------------------------------------ listByArtist

    @Test
    void listByArtistReturnsThePublishedAlbumsOfThatArtist() {
        when(albumRepository.findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(anyLong(), any(), anyLong(), any()))
                .thenReturn(albums(3, 2));

        CursorPage<AlbumResponse> page = service.listByArtist(ARTIST_ID, null, 20, VIEWER);

        verify(albumRepository).findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(
                eq(ARTIST_ID), eq(ContentStatus.PUBLISHED), eq(Long.MAX_VALUE), any());
        assertEquals(2, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void listByArtistPaginatesWithTheExtraRow() {
        when(albumRepository.findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(anyLong(), any(), anyLong(), any()))
                .thenReturn(albums(3, 2, 1));

        CursorPage<AlbumResponse> page = service.listByArtist(ARTIST_ID, 10L, 2, VIEWER);

        assertEquals(2, page.items().size());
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
        verify(albumRepository, never()).findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(any(), any(), any(), any());
    }

    @Test
    void listByArtistWithoutAViewerSkipsTheBlockCheck() {
        when(albumRepository.findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(anyLong(), any(), anyLong(), any()))
                .thenReturn(albums(3));

        CursorPage<AlbumResponse> page = service.listByArtist(ARTIST_ID, null, 20, null);

        assertEquals(1, page.items().size());
        verifyNoInteractions(blockRepository);
    }

    // ------------------------------------------------------------------ toResponses

    @Test
    void toResponsesOfNullOrEmptyIsEmptyWithoutAnyQuery() {
        assertTrue(service.toResponses(null, VIEWER).isEmpty());
        assertTrue(service.toResponses(List.of(), VIEWER).isEmpty());

        verifyNoInteractions(artistRepository, savedAlbumRepository);
    }

    @Test
    void toResponsesPreservesTheOrderOfTheInput() {
        List<AlbumResponse> result = service.toResponses(albums(3, 9, 5), VIEWER);

        assertEquals(List.of(3L, 9L, 5L), result.stream().map(AlbumResponse::id).toList());
    }

    @Test
    void toResponsesLoadsArtistsAndSavedFlagsWithOneQueryEach() {
        service.toResponses(albums(1, 2, 3, 4), VIEWER);

        verify(artistRepository, times(1)).findByIdIn(anyCollection());
        verify(savedAlbumRepository, times(1)).findByUserIdAndAlbumIdIn(eq(VIEWER), anyCollection());
        verify(artistRepository, never()).findById(anyLong());
    }

    @Test
    void toResponsesMarksTheSavedAlbumsOnly() {
        when(savedAlbumRepository.findByUserIdAndAlbumIdIn(eq(VIEWER), anyCollection()))
                .thenReturn(List.of(new SavedAlbum(VIEWER, 2L)));

        List<AlbumResponse> result = service.toResponses(albums(1, 2, 3), VIEWER);

        assertEquals(List.of(false, true, false), result.stream().map(AlbumResponse::saved).toList());
    }

    @Test
    void toResponsesWithoutAViewerNeverSavesAnything() {
        List<AlbumResponse> result = service.toResponses(albums(1, 2), null);

        assertTrue(result.stream().noneMatch(AlbumResponse::saved));
        verify(savedAlbumRepository, never()).findByUserIdAndAlbumIdIn(any(), anyCollection());
    }

    @Test
    void toResponsesLeavesOutAnAlbumWhoseArtistNoLongerExists() {
        List<Album> input = albums(1, 2);
        input.add(TestData.album(3, 555L, ContentStatus.PUBLISHED));   // artist 555 does not exist

        List<AlbumResponse> result = service.toResponses(input, VIEWER);

        assertEquals(List.of(1L, 2L), result.stream().map(AlbumResponse::id).toList());
    }

    // ------------------------------------------------------------------ block rules (the ARTIST blocks the VIEWER)

    @Test
    void aViewerWhoBlockedTheArtistStillSeesTheAlbum() {
        stubAlbum(TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED));
        when(blockRepository.existsByBlockerIdAndBlockedId(VIEWER, OWNER_USER)).thenReturn(true);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(false);

        assertEquals(1L, service.get(1L, VIEWER).id());
    }

    @Test
    void isHiddenByBlockIsTrueOnlyWhenTheArtistBlockedTheViewer() {
        Album album = TestData.album(1, ARTIST_ID, ContentStatus.PUBLISHED);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER_USER, VIEWER)).thenReturn(true);

        assertTrue(service.isHiddenByBlock(album, VIEWER));
        assertFalse(service.isHiddenByBlock(album, 77L));
        assertFalse(service.isHiddenByBlock(album, OWNER_USER));
        assertFalse(service.isHiddenByBlock(album, null));
    }

    @Test
    void toResponsesLeavesOutAlbumsOfArtistsWhoBlockedTheViewer() {
        when(blockRepository.findBlockerIdsAmong(eq(VIEWER), anyCollection())).thenReturn(List.of(OWNER_USER));

        assertTrue(service.toResponses(albums(1, 2), VIEWER).isEmpty());
    }

    @Test
    void toResponsesKeepsAlbumsWhenNobodyBlockedTheViewer() {
        when(blockRepository.findBlockerIdsAmong(eq(VIEWER), anyCollection())).thenReturn(List.of());

        assertEquals(2, service.toResponses(albums(1, 2), VIEWER).size());
        verify(blockRepository, times(1)).findBlockerIdsAmong(eq(VIEWER), anyCollection());
    }

    @Test
    void toResponsesWithoutAViewerOrForTheOwnerDoesNotLookForBlocks() {
        service.toResponses(albums(1), null);
        service.toResponses(albums(1), OWNER_USER);

        verifyNoInteractions(blockRepository);
    }
}

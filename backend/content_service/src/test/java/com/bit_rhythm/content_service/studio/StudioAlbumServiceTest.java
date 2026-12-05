package com.bit_rhythm.content_service.studio;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.album.AlbumService;
import com.bit_rhythm.content_service.album.dto.AlbumRequest;
import com.bit_rhythm.content_service.album.dto.AlbumResponse;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistService;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.library.SavedAlbumRepository;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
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
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudioAlbumServiceTest {

    private static final long USER = 42L;
    private static final long ARTIST_ID = 10L;
    private static final String COVER = TestData.COVER_BUCKET;

    @Mock ArtistService artistService;
    @Mock CoverKeyChecker coverKeyChecker;
    @Mock AlbumRepository albumRepository;
    @Mock TrackRepository trackRepository;
    @Mock SavedAlbumRepository savedAlbumRepository;
    @Mock AlbumService albumService;
    @Mock StorageClient storageClient;

    Artist artist = TestData.artist(ARTIST_ID, USER);
    StudioAlbumService service;

    @BeforeEach
    void setUp() {
        StudioOwnership ownership = new StudioOwnership(artistService, trackRepository, albumRepository);
        service = new StudioAlbumService(ownership, coverKeyChecker, albumRepository, trackRepository, savedAlbumRepository,
                albumService, storageClient, TestData.transactionTemplate(), TestData.properties());

        when(artistService.requireOwnedBy(USER)).thenReturn(artist);
        when(albumRepository.save(any(Album.class))).thenAnswer(i -> i.getArgument(0));
        when(albumService.toResponses(anyList(), eq(USER))).thenAnswer(i -> {
            List<Album> albums = i.getArgument(0);
            return albums.stream().map(a -> new AlbumResponse(a, artist, null, false)).toList();
        });
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private Album owned(Album album) {
        when(albumRepository.findById(album.getId())).thenReturn(Optional.of(album));
        return album;
    }

    private static AlbumRequest request(String title, LocalDate date, String coverKey) {
        return new AlbumRequest(title, date, coverKey);
    }

    // ------------------------------------------------------------------ ownership

    @Test
    void everyMethodRequiresAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));
        AlbumRequest request = request("A", null, null);

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.create(USER, request));
        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.list(USER, null, 10));
        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.update(USER, 1L, request));
        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.delete(USER, 1L));
        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.publish(USER, 1L));
        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.unpublish(USER, 1L));
        verify(albumRepository, never()).save(any());
    }

    @Test
    void anAlbumOfAnotherArtistIsNotFoundForUpdateDeletePublishUnpublish() {
        owned(TestData.album(5, 999L, ContentStatus.DRAFT));
        AlbumRequest request = request("A", null, null);

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.update(USER, 5L, request));
        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.delete(USER, 5L));
        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.publish(USER, 5L));
        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.unpublish(USER, 5L));
        verify(albumRepository, never()).save(any());
        verify(albumRepository, never()).deleteById(anyLong());
    }

    @Test
    void anUnknownAlbumIsNotFound() {
        when(albumRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.publish(USER, 404L));
    }

    // ------------------------------------------------------------------ create

    @Test
    void createMakesADraftAlbumOfTheArtist() {
        LocalDate date = LocalDate.of(2026, 5, 1);

        AlbumResponse response = service.create(USER, request("My album", date, null));

        ArgumentCaptor<Album> saved = ArgumentCaptor.forClass(Album.class);
        verify(albumRepository).save(saved.capture());
        Album album = saved.getValue();
        assertEquals(ARTIST_ID, album.getArtistId());
        assertEquals("My album", album.getTitle());
        assertEquals(date, album.getReleaseDate());
        assertEquals(ContentStatus.DRAFT, album.getStatus());
        assertNull(album.getPublishedAt());
        assertEquals("My album", response.title());
        assertEquals(ContentStatus.DRAFT, response.status());
    }

    @Test
    void createValidatesTheCoverKeyWithTheUserIdAndStoresIt() {
        service.create(USER, request("A", null, "covers/42/c.jpg"));

        verify(coverKeyChecker).check(USER, "covers/42/c.jpg");
        ArgumentCaptor<Album> saved = ArgumentCaptor.forClass(Album.class);
        verify(albumRepository).save(saved.capture());
        assertEquals("covers/42/c.jpg", saved.getValue().getCoverKey());
    }

    @Test
    void createWithARejectedCoverKeyIsNotSaved() {
        doThrow(new ContentException(ContentErrorCode.COVER_NOT_UPLOADED)).when(coverKeyChecker).check(USER, "covers/1/x.jpg");

        assertCode(ContentErrorCode.COVER_NOT_UPLOADED, () -> service.create(USER, request("A", null, "covers/1/x.jpg")));
        verify(albumRepository, never()).save(any());
    }

    // ------------------------------------------------------------------ list

    @Test
    void listUsesTheArtistIdMaxLongCursorAndOneExtraRow() {
        when(albumRepository.findByArtistIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());

        CursorPage<AlbumResponse> page = service.list(USER, null, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(albumRepository).findByArtistIdAndIdLessThanOrderByIdDesc(eq(ARTIST_ID), eq(Long.MAX_VALUE), pageable.capture());
        assertEquals(21, pageable.getValue().getPageSize());
        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
    }

    @Test
    void listWithAnExtraRowHasANextCursor() {
        List<Album> rows = new ArrayList<>(List.of(
                TestData.album(9, ARTIST_ID, ContentStatus.DRAFT),
                TestData.album(8, ARTIST_ID, ContentStatus.PUBLISHED),
                TestData.album(7, ARTIST_ID, ContentStatus.HIDDEN)));
        when(albumRepository.findByArtistIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(rows);

        CursorPage<AlbumResponse> page = service.list(USER, 100L, 2);

        assertEquals(List.of(9L, 8L), page.items().stream().map(AlbumResponse::id).toList());
        assertEquals(8L, page.nextCursor());
    }

    @Test
    void listClampsTheSize() {
        when(albumRepository.findByArtistIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);

        service.list(USER, null, 0);
        service.list(USER, null, 1000);

        verify(albumRepository, times(2)).findByArtistIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), pageable.capture());
        assertEquals(2, pageable.getAllValues().get(0).getPageSize());
        assertEquals(51, pageable.getAllValues().get(1).getPageSize());
    }

    // ------------------------------------------------------------------ update

    @Test
    void updateChangesTitleAndReleaseDateButNotTheStatus() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.PUBLISHED));
        LocalDate date = LocalDate.of(2026, 6, 6);

        AlbumResponse response = service.update(USER, 5L, request("New", date, null));

        assertEquals("New", album.getTitle());
        assertEquals(date, album.getReleaseDate());
        assertEquals(ContentStatus.PUBLISHED, album.getStatus());
        assertEquals("New", response.title());
        verify(albumRepository).save(album);
    }

    @Test
    void updateWithANewCoverChecksItAndDeletesTheOldObjectAfterTheSave() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/old.jpg");

        service.update(USER, 5L, request("A", null, "covers/42/new.jpg"));

        verify(coverKeyChecker).check(USER, "covers/42/new.jpg");
        InOrder order = inOrder(albumRepository, storageClient);
        order.verify(albumRepository).save(album);
        order.verify(storageClient).delete(COVER, "covers/42/old.jpg");
        assertEquals("covers/42/new.jpg", album.getCoverKey());
    }

    @Test
    void updateWithTheSameCoverKeyChecksAndDeletesNothing() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/same.jpg");

        service.update(USER, 5L, request("A", null, "covers/42/same.jpg"));

        verifyNoInteractions(coverKeyChecker);
        verify(storageClient, never()).delete(anyString(), anyString());
    }

    @Test
    void updateWithANullCoverKeyRemovesTheCoverAndDeletesTheOldObject() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/old.jpg");

        service.update(USER, 5L, request("A", null, null));

        assertNull(album.getCoverKey());
        verify(storageClient).delete(COVER, "covers/42/old.jpg");
    }

    @Test
    void updateWithARejectedCoverKeyChangesNothing() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/old.jpg");
        doThrow(new ContentException(ContentErrorCode.COVER_TYPE_NOT_ALLOWED)).when(coverKeyChecker).check(USER, "covers/42/x.gif");

        assertCode(ContentErrorCode.COVER_TYPE_NOT_ALLOWED, () -> service.update(USER, 5L, request("Changed", null, "covers/42/x.gif")));

        assertEquals("Album 5", album.getTitle());
        assertEquals("covers/42/old.jpg", album.getCoverKey());
        verify(albumRepository, never()).save(any());
        verify(storageClient, never()).delete(anyString(), anyString());
    }

    @Test
    void updateSucceedsWhenDeletingTheOldCoverFails() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/old.jpg");
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(COVER, "covers/42/old.jpg");

        assertDoesNotThrow(() -> service.update(USER, 5L, request("A", null, "covers/42/new.jpg")));
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deleteDetachesTheTracksRemovesSavesAndTheAlbumThenTheCover() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.PUBLISHED));
        album.setCoverKey("covers/42/c.jpg");
        Track t1 = TestData.publishedTrack(1, ARTIST_ID);
        t1.setAlbumId(5L);
        t1.setTrackNumber(1);
        Track t2 = TestData.publishedTrack(2, ARTIST_ID);
        t2.setAlbumId(5L);
        t2.setTrackNumber(2);
        List<Track> tracks = List.of(t1, t2);
        when(trackRepository.findByAlbumIdOrderByTrackNumberAscIdAsc(5L)).thenReturn(tracks);

        service.delete(USER, 5L);

        assertNull(t1.getAlbumId());
        assertNull(t1.getTrackNumber());
        assertNull(t2.getAlbumId());
        assertNull(t2.getTrackNumber());
        // the tracks themselves survive and keep their status
        assertEquals(ContentStatus.PUBLISHED, t1.getStatus());
        InOrder order = inOrder(trackRepository, savedAlbumRepository, albumRepository, storageClient);
        order.verify(trackRepository).saveAll(tracks);
        order.verify(savedAlbumRepository).deleteAllOfAlbum(5L);
        order.verify(albumRepository).deleteById(5L);
        order.verify(storageClient).delete(COVER, "covers/42/c.jpg");
        verify(trackRepository, never()).deleteById(anyLong());
    }

    @Test
    void deleteOfAnEmptyAlbumWithoutCoverNeverCallsStorage() {
        owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        when(trackRepository.findByAlbumIdOrderByTrackNumberAscIdAsc(5L)).thenReturn(List.of());

        service.delete(USER, 5L);

        verify(albumRepository).deleteById(5L);
        verifyNoInteractions(storageClient);
    }

    @Test
    void deleteKeepsTheCoverObjectWhenTheTransactionFails() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/c.jpg");
        doThrow(new RuntimeException("db error")).when(albumRepository).deleteById(5L);

        assertThrows(RuntimeException.class, () -> service.delete(USER, 5L));

        verifyNoInteractions(storageClient);
    }

    @Test
    void deleteSucceedsWhenTheCoverObjectCannotBeDeleted() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));
        album.setCoverKey("covers/42/c.jpg");
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(COVER, "covers/42/c.jpg");

        assertDoesNotThrow(() -> service.delete(USER, 5L));
    }

    // ------------------------------------------------------------------ publish / unpublish

    @Test
    void publishADraftSetsPublishedAtAndDoesNotTouchTheTracks() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.DRAFT));

        AlbumResponse response = service.publish(USER, 5L);

        assertEquals(ContentStatus.PUBLISHED, album.getStatus());
        assertNotNull(album.getPublishedAt());
        assertEquals(ContentStatus.PUBLISHED, response.status());
        verify(albumRepository).save(album);
        verify(trackRepository, never()).saveAll(any());
        verify(trackRepository, never()).save(any());
    }

    @Test
    void publishAHiddenAlbumKeepsTheFirstPublishedAt() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.HIDDEN));
        Instant first = Instant.parse("2025-03-03T00:00:00Z");
        album.setPublishedAt(first);

        service.publish(USER, 5L);

        assertEquals(ContentStatus.PUBLISHED, album.getStatus());
        assertEquals(first, album.getPublishedAt());
    }

    @Test
    void publishAnAlreadyPublishedAlbumIsIdempotent() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.PUBLISHED));
        Instant first = album.getPublishedAt();

        AlbumResponse response = service.publish(USER, 5L);

        assertEquals(ContentStatus.PUBLISHED, response.status());
        assertEquals(first, album.getPublishedAt());
        verify(albumRepository, never()).save(any());
    }

    @Test
    void publishATakenDownAlbumIsRefused() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.TAKEN_DOWN));

        assertCode(ContentErrorCode.TAKEN_DOWN, () -> service.publish(USER, 5L));

        assertEquals(ContentStatus.TAKEN_DOWN, album.getStatus());
        verify(albumRepository, never()).save(any());
    }

    @Test
    void unpublishHidesAPublishedAlbum() {
        Album album = owned(TestData.album(5, ARTIST_ID, ContentStatus.PUBLISHED));

        AlbumResponse response = service.unpublish(USER, 5L);

        assertEquals(ContentStatus.HIDDEN, album.getStatus());
        assertEquals(ContentStatus.HIDDEN, response.status());
        verify(albumRepository).save(album);
    }

    @Test
    void unpublishLeavesDraftHiddenAndTakenDownAlbumsAsTheyAre() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            Album album = owned(TestData.album(5, ARTIST_ID, status));

            AlbumResponse response = service.unpublish(USER, 5L);

            assertEquals(status, album.getStatus());
            assertEquals(status, response.status());
        }
        verify(albumRepository, never()).save(any());
    }
}

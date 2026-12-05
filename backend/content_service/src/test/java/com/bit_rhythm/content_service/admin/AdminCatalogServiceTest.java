package com.bit_rhythm.content_service.admin;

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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminCatalogServiceTest {

    private static final long ADMIN = 1L;
    private static final long ARTIST_ID = 10L;

    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock TrackService trackService;
    @Mock AlbumService albumService;

    AdminCatalogService service;

    @BeforeEach
    void setUp() {
        service = new AdminCatalogService(trackRepository, albumRepository, trackService, albumService, TestData.properties());
        when(trackService.toResponses(anyList(), any())).thenReturn(List.of());
        when(albumService.toResponses(anyList(), any())).thenReturn(List.of());
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private Track stubTrack(ContentStatus status) {
        Track track = TestData.track(5L, ARTIST_ID, status);
        when(trackRepository.findById(5L)).thenReturn(Optional.of(track));
        return track;
    }

    private Album stubAlbum(ContentStatus status) {
        Album album = TestData.album(6L, ARTIST_ID, status);
        when(albumRepository.findById(6L)).thenReturn(Optional.of(album));
        return album;
    }

    // ------------------------------------------------------------------ tracks

    @Test
    void tracksWithoutAStatusListEveryStatus() {
        when(trackRepository.findByIdLessThanOrderByIdDesc(eq(Long.MAX_VALUE), any(Pageable.class))).thenReturn(List.of());

        CursorPage<TrackResponse> page = service.tracks(null, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verify(trackRepository, never()).findByStatusAndIdLessThanOrderByIdDesc(any(), any(), any());
    }

    @Test
    void tracksWithAStatusFilterOnThatStatus() {
        when(trackRepository.findByStatusAndIdLessThanOrderByIdDesc(eq(ContentStatus.TAKEN_DOWN), eq(50L), any(Pageable.class)))
                .thenReturn(List.of());

        service.tracks(ContentStatus.TAKEN_DOWN, 50L, 20);

        verify(trackRepository).findByStatusAndIdLessThanOrderByIdDesc(eq(ContentStatus.TAKEN_DOWN), eq(50L), any(Pageable.class));
        verify(trackRepository, never()).findByIdLessThanOrderByIdDesc(any(), any());
    }

    @Test
    void tracksGiveACursorWhenThereIsMoreAndAskForOneExtraRow() {
        when(trackRepository.findByIdLessThanOrderByIdDesc(any(), any(Pageable.class))).thenReturn(List.of(
                TestData.track(30L, ARTIST_ID, ContentStatus.PUBLISHED), TestData.track(29L, ARTIST_ID, ContentStatus.DRAFT),
                TestData.track(28L, ARTIST_ID, ContentStatus.HIDDEN)));

        CursorPage<TrackResponse> page = service.tracks(null, null, 2);

        assertEquals(29L, page.nextCursor());
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(trackRepository).findByIdLessThanOrderByIdDesc(any(), pageable.capture());
        assertEquals(3, pageable.getValue().getPageSize());
    }

    @Test
    void tracksShowNoViewerSpecificData() {
        when(trackRepository.findByIdLessThanOrderByIdDesc(any(), any(Pageable.class))).thenReturn(List.of());

        service.tracks(null, null, 20);

        verify(trackService).toResponses(anyList(), eq(null));
    }

    @Test
    void tracksClampTheSize() {
        when(trackRepository.findByIdLessThanOrderByIdDesc(any(), any(Pageable.class))).thenReturn(List.of());

        service.tracks(null, null, 100_000);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(trackRepository).findByIdLessThanOrderByIdDesc(any(), pageable.capture());
        assertEquals(51, pageable.getValue().getPageSize());
    }

    // ------------------------------------------------------------------ take down / restore a track

    @Test
    void takingDownAPublishedTrackSetsTakenDown() {
        Track track = stubTrack(ContentStatus.PUBLISHED);

        service.takeDownTrack(5L, ADMIN);

        assertEquals(ContentStatus.TAKEN_DOWN, track.getStatus());
        verify(trackRepository).save(track);
    }

    @Test
    void anAdminCanTakeDownADraftOrAHiddenTrackToo() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN)) {
            Track track = stubTrack(status);

            service.takeDownTrack(5L, ADMIN);

            assertEquals(ContentStatus.TAKEN_DOWN, track.getStatus());
        }
    }

    @Test
    void takingDownAnAlreadyTakenDownTrackIsIdempotent() {
        stubTrack(ContentStatus.TAKEN_DOWN);

        assertDoesNotThrow(() -> service.takeDownTrack(5L, ADMIN));

        verify(trackRepository, never()).save(any());
    }

    @Test
    void takingDownAnUnknownTrackIsNotFound() {
        when(trackRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.takeDownTrack(404L, ADMIN));
    }

    @Test
    void restoringATakenDownTrackGoesToHiddenNotPublished() {
        Track track = stubTrack(ContentStatus.TAKEN_DOWN);

        service.restoreTrack(5L);

        assertEquals(ContentStatus.HIDDEN, track.getStatus());
        verify(trackRepository).save(track);
    }

    @Test
    void restoringATrackThatIsNotTakenDownChangesNothing() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.PUBLISHED, ContentStatus.HIDDEN)) {
            Track track = stubTrack(status);

            service.restoreTrack(5L);

            assertEquals(status, track.getStatus());
        }
        verify(trackRepository, never()).save(any());
    }

    @Test
    void restoringAnUnknownTrackIsNotFound() {
        when(trackRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.restoreTrack(404L));
    }

    // ------------------------------------------------------------------ albums

    @Test
    void albumsWithoutAStatusListEveryStatus() {
        when(albumRepository.findByIdLessThanOrderByIdDesc(eq(Long.MAX_VALUE), any(Pageable.class))).thenReturn(List.of());

        CursorPage<AlbumResponse> page = service.albums(null, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verify(albumRepository, never()).findByStatusAndIdLessThanOrderByIdDesc(any(), any(), any());
    }

    @Test
    void albumsWithAStatusFilterOnThatStatus() {
        when(albumRepository.findByStatusAndIdLessThanOrderByIdDesc(eq(ContentStatus.HIDDEN), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(List.of());

        service.albums(ContentStatus.HIDDEN, null, 20);

        verify(albumRepository).findByStatusAndIdLessThanOrderByIdDesc(eq(ContentStatus.HIDDEN), eq(Long.MAX_VALUE), any(Pageable.class));
    }

    @Test
    void albumsGiveACursorWhenThereIsMore() {
        when(albumRepository.findByIdLessThanOrderByIdDesc(any(), any(Pageable.class))).thenReturn(List.of(
                TestData.album(30L, ARTIST_ID, ContentStatus.PUBLISHED), TestData.album(29L, ARTIST_ID, ContentStatus.PUBLISHED),
                TestData.album(28L, ARTIST_ID, ContentStatus.PUBLISHED)));

        assertEquals(29L, service.albums(null, null, 2).nextCursor());
    }

    @Test
    void takingDownAnAlbumLeavesItsTracksAlone() {
        Album album = stubAlbum(ContentStatus.PUBLISHED);

        service.takeDownAlbum(6L, ADMIN);

        assertEquals(ContentStatus.TAKEN_DOWN, album.getStatus());
        verify(albumRepository).save(album);
        verifyNoInteractions(trackRepository);
    }

    @Test
    void takingDownAnAlreadyTakenDownAlbumIsIdempotent() {
        stubAlbum(ContentStatus.TAKEN_DOWN);

        assertDoesNotThrow(() -> service.takeDownAlbum(6L, ADMIN));
        verify(albumRepository, never()).save(any());
    }

    @Test
    void takingDownAnUnknownAlbumIsNotFound() {
        when(albumRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.takeDownAlbum(404L, ADMIN));
    }

    @Test
    void restoringATakenDownAlbumGoesToHidden() {
        Album album = stubAlbum(ContentStatus.TAKEN_DOWN);

        service.restoreAlbum(6L);

        assertEquals(ContentStatus.HIDDEN, album.getStatus());
        verify(albumRepository).save(album);
    }

    @Test
    void restoringAnAlbumThatIsNotTakenDownChangesNothing() {
        Album album = stubAlbum(ContentStatus.PUBLISHED);

        service.restoreAlbum(6L);

        assertEquals(ContentStatus.PUBLISHED, album.getStatus());
        verify(albumRepository, never()).save(any());
    }

    @Test
    void restoringAnUnknownAlbumIsNotFound() {
        when(albumRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.restoreAlbum(404L));
    }
}

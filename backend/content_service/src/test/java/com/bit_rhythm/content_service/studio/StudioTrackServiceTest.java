package com.bit_rhythm.content_service.studio;

import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistService;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.config.ContentProperties;
import com.bit_rhythm.content_service.event.ContentEventPublisher;
import com.bit_rhythm.content_service.genre.GenreRepository;
import com.bit_rhythm.content_service.history.PlayHistoryRepository;
import com.bit_rhythm.content_service.library.TrackLikeRepository;
import com.bit_rhythm.content_service.lyrics.CreditRepository;
import com.bit_rhythm.content_service.lyrics.LyricsRepository;
import com.bit_rhythm.content_service.playlist.PlaylistRepository;
import com.bit_rhythm.content_service.playlist.PlaylistTrack;
import com.bit_rhythm.content_service.playlist.PlaylistTrackRepository;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.AudioStatus;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
import com.bit_rhythm.content_service.track.TrackService;
import com.bit_rhythm.content_service.track.dto.TrackRequest;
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
import org.springframework.data.domain.Pageable;

import java.time.Instant;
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
class StudioTrackServiceTest {

    private static final long USER = 7L;
    private static final long ARTIST_ID = 10L;
    private static final long OTHER_ARTIST_ID = 99L;
    private static final long TRACK_ID = 500L;
    private static final long ALBUM_ID = 300L;
    private static final long GENRE_ID = 3L;
    private static final String COVER_BUCKET = TestData.COVER_BUCKET;
    private static final String AUDIO_BUCKET = TestData.AUDIO_BUCKET;

    @Mock ArtistService artistService;
    @Mock AlbumRepository albumRepository;
    @Mock CoverKeyChecker coverKeyChecker;
    @Mock TrackRepository trackRepository;
    @Mock GenreRepository genreRepository;
    @Mock PlaylistRepository playlistRepository;
    @Mock PlaylistTrackRepository playlistTrackRepository;
    @Mock TrackLikeRepository trackLikeRepository;
    @Mock PlayHistoryRepository playHistoryRepository;
    @Mock LyricsRepository lyricsRepository;
    @Mock CreditRepository creditRepository;
    @Mock TrackService trackService;
    @Mock ContentEventPublisher eventPublisher;
    @Mock StorageClient storageClient;

    StudioTrackService service;
    Artist artist = TestData.artist(ARTIST_ID, USER);
    ContentProperties properties = TestData.properties();

    @BeforeEach
    void setUp() {
        StudioOwnership ownership = new StudioOwnership(artistService, trackRepository, albumRepository);
        service = new StudioTrackService(ownership, coverKeyChecker, trackRepository, genreRepository, playlistRepository,
                playlistTrackRepository, trackLikeRepository, playHistoryRepository, lyricsRepository, creditRepository,
                trackService, eventPublisher, storageClient, TestData.transactionTemplate(), properties);

        when(artistService.requireOwnedBy(USER)).thenReturn(artist);
        when(trackRepository.save(any(Track.class))).thenAnswer(i -> i.getArgument(0));
        when(genreRepository.existsById(GENRE_ID)).thenReturn(true);
        // the response mirrors the entity, so the tests can see what the service stored
        when(trackService.toResponses(anyList(), any())).thenAnswer(i -> ((List<Track>) i.getArgument(0)).stream().map(this::response).toList());
    }

    private TrackResponse response(Track t) {
        return new TrackResponse(t.getId(), t.getTitle(), t.getArtistId(), "Artist", t.getAlbumId(), null, t.getTrackNumber(), null,
                null, t.getDurationSeconds(), t.isExplicitContent(), t.getPlayCount(), t.getLikeCount(), t.getStatus(),
                t.getAudioStatus(), t.getPublishedAt(), false);
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private static TrackRequest request(String title, Long albumId, Integer trackNumber, Long genreId, boolean explicit, String coverKey) {
        return new TrackRequest(title, albumId, trackNumber, genreId, explicit, coverKey);
    }

    private static TrackRequest simple(String title) {
        return request(title, null, null, null, false, null);
    }

    private Track stubTrack(Track track) {
        when(trackRepository.findById(track.getId())).thenReturn(Optional.of(track));
        return track;
    }

    private Track stubOwnTrack(ContentStatus status, AudioStatus audioStatus) {
        Track track = TestData.track(TRACK_ID, ARTIST_ID, status);
        track.setAudioStatus(audioStatus);
        return stubTrack(track);
    }

    private void stubOwnAlbum() {
        when(albumRepository.findById(ALBUM_ID)).thenReturn(Optional.of(TestData.album(ALBUM_ID, ARTIST_ID, ContentStatus.DRAFT)));
    }

    // ------------------------------------------------------------------ create

    @Test
    void aUserWithoutAnArtistProfileCannotCreateTracks() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.create(USER, simple("x")));
        verify(trackRepository, never()).save(any());
    }

    @Test
    void createMakesADraftWithoutAudioForTheArtistOfTheUser() {
        TrackResponse response = service.create(USER, request("Hello", null, null, GENRE_ID, true, null));

        ArgumentCaptor<Track> saved = ArgumentCaptor.forClass(Track.class);
        verify(trackRepository).save(saved.capture());
        Track track = saved.getValue();
        assertEquals(ARTIST_ID, track.getArtistId());   // artists.id, not the user id
        assertEquals("Hello", track.getTitle());
        assertEquals(GENRE_ID, track.getGenreId());
        assertTrue(track.isExplicitContent());
        assertEquals(ContentStatus.DRAFT, track.getStatus());
        assertEquals(AudioStatus.PENDING_UPLOAD, track.getAudioStatus());
        assertNull(track.getPublishedAt());
        assertNull(track.getAudioKey());
        assertEquals(ContentStatus.DRAFT, response.status());
    }

    @Test
    void createRefusesAnAlbumOfAnotherArtist() {
        when(albumRepository.findById(ALBUM_ID)).thenReturn(Optional.of(TestData.album(ALBUM_ID, OTHER_ARTIST_ID, ContentStatus.PUBLISHED)));

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.create(USER, request("x", ALBUM_ID, 1, null, false, null)));
        verify(trackRepository, never()).save(any());
    }

    @Test
    void createRefusesAnUnknownAlbum() {
        when(albumRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.create(USER, request("x", 404L, 1, null, false, null)));
    }

    @Test
    void createRefusesAnUnknownGenre() {
        when(genreRepository.existsById(404L)).thenReturn(false);

        assertCode(ContentErrorCode.GENRE_NOT_FOUND, () -> service.create(USER, request("x", null, null, 404L, false, null)));
        verify(trackRepository, never()).save(any());
    }

    @Test
    void createInAnOwnAlbumKeepsTheTrackNumber() {
        stubOwnAlbum();

        service.create(USER, request("x", ALBUM_ID, 4, null, false, null));

        ArgumentCaptor<Track> saved = ArgumentCaptor.forClass(Track.class);
        verify(trackRepository).save(saved.capture());
        assertEquals(ALBUM_ID, saved.getValue().getAlbumId());
        assertEquals(4, saved.getValue().getTrackNumber());
    }

    @Test
    void aTrackNumberWithoutAnAlbumIsDropped() {
        service.create(USER, request("x", null, 4, null, false, null));

        ArgumentCaptor<Track> saved = ArgumentCaptor.forClass(Track.class);
        verify(trackRepository).save(saved.capture());
        assertNull(saved.getValue().getTrackNumber());
    }

    @Test
    void createChecksANewCoverKeyForTheCaller() {
        service.create(USER, request("x", null, null, null, false, "covers/7/a.png"));

        verify(coverKeyChecker).check(USER, "covers/7/a.png");
    }

    @Test
    void createWithoutACoverChecksNothing() {
        service.create(USER, simple("x"));

        verify(coverKeyChecker, never()).check(any(), any());
    }

    @Test
    void createWithABadCoverKeyIsRefusedAndNothingIsSaved() {
        doThrow(new ContentException(ContentErrorCode.COVER_NOT_UPLOADED)).when(coverKeyChecker).check(USER, "covers/8/a.png");

        assertCode(ContentErrorCode.COVER_NOT_UPLOADED, () -> service.create(USER, request("x", null, null, null, false, "covers/8/a.png")));
        verify(trackRepository, never()).save(any());
    }

    // ------------------------------------------------------------------ list / get

    @Test
    void listNeedsAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.list(USER, null, 20));
    }

    @Test
    void listShowsEveryStatusNewestFirstWithACursorWhenThereIsMore() {
        when(trackRepository.findByArtistIdAndIdLessThanOrderByIdDesc(eq(ARTIST_ID), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(List.of(TestData.track(30L, ARTIST_ID, ContentStatus.DRAFT), TestData.track(29L, ARTIST_ID, ContentStatus.HIDDEN),
                        TestData.track(28L, ARTIST_ID, ContentStatus.TAKEN_DOWN)));

        CursorPage<TrackResponse> page = service.list(USER, null, 2);

        assertEquals(List.of(30L, 29L), page.items().stream().map(TrackResponse::id).toList());
        assertEquals(29L, page.nextCursor());
    }

    @Test
    void listLastPageHasNoCursorAndIsEmptyForANewArtist() {
        when(trackRepository.findByArtistIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        CursorPage<TrackResponse> page = service.list(USER, 28L, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
    }

    @Test
    void listClampsTheSize() {
        when(trackRepository.findByArtistIdAndIdLessThanOrderByIdDesc(any(), any(), any(Pageable.class))).thenReturn(List.of());

        service.list(USER, null, 9999);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(trackRepository).findByArtistIdAndIdLessThanOrderByIdDesc(any(), any(), pageable.capture());
        assertEquals(51, pageable.getValue().getPageSize());
    }

    @Test
    void getShowsAnOwnTrackOfAnyStatus() {
        stubOwnTrack(ContentStatus.TAKEN_DOWN, AudioStatus.READY);

        TrackResponse response = service.get(USER, TRACK_ID);

        assertEquals(TRACK_ID, response.id());
        assertEquals(ContentStatus.TAKEN_DOWN, response.status());
        assertEquals(AudioStatus.READY, response.audioStatus());
    }

    @Test
    void aTrackOfAnotherArtistIsNotFound() {
        stubTrack(TestData.track(TRACK_ID, OTHER_ARTIST_ID, ContentStatus.PUBLISHED));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(USER, TRACK_ID));
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.update(USER, TRACK_ID, simple("x")));
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.delete(USER, TRACK_ID));
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.publish(USER, TRACK_ID));
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.unpublish(USER, TRACK_ID));
        verify(trackRepository, never()).save(any());
        verify(trackRepository, never()).deleteById(any());
    }

    @Test
    void anUnknownTrackIsNotFound() {
        when(trackRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(USER, 404L));
    }

    // ------------------------------------------------------------------ update

    @Test
    void updateChangesTheEditableFieldsAndNothingElse() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        track.setPlayCount(1000);
        track.setLikeCount(50);
        stubTrack(track);
        stubOwnAlbum();

        service.update(USER, TRACK_ID, request("New title", ALBUM_ID, 2, GENRE_ID, true, null));

        assertEquals("New title", track.getTitle());
        assertEquals(ALBUM_ID, track.getAlbumId());
        assertEquals(2, track.getTrackNumber());
        assertEquals(GENRE_ID, track.getGenreId());
        assertTrue(track.isExplicitContent());
        // never touched by an update
        assertEquals(ContentStatus.PUBLISHED, track.getStatus());
        assertEquals(AudioStatus.READY, track.getAudioStatus());
        assertEquals("audio/" + TRACK_ID + "/file.mp3", track.getAudioKey());
        assertEquals(1000, track.getPlayCount());
        assertEquals(50, track.getLikeCount());
        verify(trackRepository).save(track);
    }

    @Test
    void updateValidatesTheReferencesLikeCreate() {
        stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);
        when(albumRepository.findById(ALBUM_ID)).thenReturn(Optional.of(TestData.album(ALBUM_ID, OTHER_ARTIST_ID, ContentStatus.DRAFT)));
        when(genreRepository.existsById(404L)).thenReturn(false);

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.update(USER, TRACK_ID, request("x", ALBUM_ID, 1, null, false, null)));
        assertCode(ContentErrorCode.GENRE_NOT_FOUND, () -> service.update(USER, TRACK_ID, request("x", null, null, 404L, false, null)));
        verify(trackRepository, never()).save(any());
    }

    @Test
    void aNewCoverReplacesTheOldObjectAfterTheUpdate() {
        Track track = stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);
        track.setCoverKey("covers/7/old.png");

        service.update(USER, TRACK_ID, request("x", null, null, null, false, "covers/7/new.png"));

        assertEquals("covers/7/new.png", track.getCoverKey());
        verify(coverKeyChecker).check(USER, "covers/7/new.png");
        InOrder order = inOrder(trackRepository, storageClient);
        order.verify(trackRepository).save(track);
        order.verify(storageClient).delete(COVER_BUCKET, "covers/7/old.png");
    }

    @Test
    void theSameCoverKeyIsNotCheckedAgainAndNothingIsDeleted() {
        Track track = stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);
        track.setCoverKey("covers/7/same.png");

        service.update(USER, TRACK_ID, request("x", null, null, null, false, "covers/7/same.png"));

        verify(coverKeyChecker, never()).check(any(), any());
        verify(storageClient, never()).delete(anyString(), anyString());
        assertEquals("covers/7/same.png", track.getCoverKey());
    }

    @Test
    void aNullCoverKeyRemovesTheCoverAndDeletesTheOldObject() {
        Track track = stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);
        track.setCoverKey("covers/7/old.png");

        service.update(USER, TRACK_ID, simple("x"));

        assertNull(track.getCoverKey());
        verify(storageClient).delete(COVER_BUCKET, "covers/7/old.png");
    }

    @Test
    void updatingATrackWithoutACoverDeletesNothing() {
        stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);

        service.update(USER, TRACK_ID, simple("x"));

        verify(storageClient, never()).delete(anyString(), anyString());
    }

    @Test
    void aFailingDeleteOfTheOldCoverDoesNotFailTheUpdate() {
        Track track = stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);
        track.setCoverKey("covers/7/old.png");
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(anyString(), anyString());

        assertDoesNotThrow(() -> service.update(USER, TRACK_ID, simple("x")));
    }

    @Test
    void aBadNewCoverKeyKeepsTheOldCoverAndDeletesNothing() {
        Track track = stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);
        track.setCoverKey("covers/7/old.png");
        doThrow(new ContentException(ContentErrorCode.COVER_NOT_UPLOADED)).when(coverKeyChecker).check(USER, "covers/7/new.png");

        assertCode(ContentErrorCode.COVER_NOT_UPLOADED, () -> service.update(USER, TRACK_ID, request("x", null, null, null, false, "covers/7/new.png")));

        assertEquals("covers/7/old.png", track.getCoverKey());
        verify(storageClient, never()).delete(anyString(), anyString());
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deleteRemovesTheTrackFromPlaylistsLikesAndHistory() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        stubTrack(track);
        PlaylistTrack inP1 = new PlaylistTrack(1L, TRACK_ID, 1);
        PlaylistTrack inP2 = new PlaylistTrack(2L, TRACK_ID, 5);
        when(playlistTrackRepository.findByTrackId(TRACK_ID)).thenReturn(List.of(inP1, inP2));

        service.delete(USER, TRACK_ID);

        verify(playlistRepository).addTracks(1L, -1);   // each playlist's trackCount is corrected
        verify(playlistRepository).addTracks(2L, -1);
        verify(playlistTrackRepository).deleteAllOfTrack(TRACK_ID);
        verify(trackLikeRepository).deleteAllOfTrack(TRACK_ID);
        verify(playHistoryRepository).deleteAllOfTrack(TRACK_ID);
        verify(creditRepository).deleteAllOfTrack(TRACK_ID);
        verify(lyricsRepository).deleteByTrackId(TRACK_ID);
        verify(trackRepository).deleteById(TRACK_ID);
    }

    @Test
    void deleteCorrectsThePlaylistCountersBeforeTheEntriesDisappear() {
        stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        when(playlistTrackRepository.findByTrackId(TRACK_ID)).thenReturn(List.of(new PlaylistTrack(1L, TRACK_ID, 1)));

        service.delete(USER, TRACK_ID);

        InOrder order = inOrder(playlistRepository, playlistTrackRepository);
        order.verify(playlistRepository).addTracks(1L, -1);
        order.verify(playlistTrackRepository).deleteAllOfTrack(TRACK_ID);
    }

    @Test
    void deleteOfATrackInNoPlaylistTouchesNoCounter() {
        stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        when(playlistTrackRepository.findByTrackId(TRACK_ID)).thenReturn(List.of());

        service.delete(USER, TRACK_ID);

        verify(playlistRepository, never()).addTracks(anyLong(), org.mockito.ArgumentMatchers.anyInt());
        verify(trackRepository).deleteById(TRACK_ID);
    }

    @Test
    void theAudioAndCoverObjectsAreDeletedOnlyAfterTheRowIsGone() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        track.setCoverKey("covers/7/c.png");
        stubTrack(track);

        service.delete(USER, TRACK_ID);

        InOrder order = inOrder(trackRepository, storageClient);
        order.verify(trackRepository).deleteById(TRACK_ID);
        order.verify(storageClient).delete(AUDIO_BUCKET, "audio/" + TRACK_ID + "/file.mp3");
        order.verify(storageClient).delete(COVER_BUCKET, "covers/7/c.png");
    }

    @Test
    void deleteOfADraftWithoutObjectsDeletesNoObject() {
        stubTrack(TestData.draftTrack(TRACK_ID, ARTIST_ID));

        service.delete(USER, TRACK_ID);

        verifyNoInteractions(storageClient);
        verify(trackRepository).deleteById(TRACK_ID);
    }

    @Test
    void aFailingObjectDeleteDoesNotFailTheDeletion() {
        stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(anyString(), anyString());

        assertDoesNotThrow(() -> service.delete(USER, TRACK_ID));
    }

    @Test
    void ifTheDatabaseFailsNoObjectIsDeleted() {
        stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        doThrow(new IllegalStateException("db down")).when(trackRepository).deleteById(TRACK_ID);

        assertThrows(IllegalStateException.class, () -> service.delete(USER, TRACK_ID));

        verifyNoInteractions(storageClient);
    }

    // ------------------------------------------------------------------ publish

    @Test
    void publishNeedsAudioThatIsReady() {
        stubOwnTrack(ContentStatus.DRAFT, AudioStatus.PENDING_UPLOAD);

        assertCode(ContentErrorCode.AUDIO_NOT_READY, () -> service.publish(USER, TRACK_ID));
        verify(trackRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void theFirstPublishSetsTheStatusTheDateAndWritesTheEvent() {
        Track track = TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.DRAFT);   // READY audio, no publishedAt
        stubTrack(track);

        Instant before = Instant.now();
        TrackResponse response = service.publish(USER, TRACK_ID);

        assertEquals(ContentStatus.PUBLISHED, track.getStatus());
        assertNotNull(track.getPublishedAt());
        assertFalse(track.getPublishedAt().isBefore(before));
        assertEquals(ContentStatus.PUBLISHED, response.status());
        verify(trackRepository).save(track);
        verify(eventPublisher).publishTrackPublished(track, artist);
    }

    @Test
    void publishKeepsTheFirstPublicationDate() {
        Instant first = Instant.parse("2025-05-05T00:00:00Z");
        Track track = TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.HIDDEN);
        track.setPublishedAt(first);
        stubTrack(track);

        service.publish(USER, TRACK_ID);

        assertEquals(ContentStatus.PUBLISHED, track.getStatus());
        assertEquals(first, track.getPublishedAt());
    }

    @Test
    void publishWritesTheEventOnlyTheFirstTime() {
        Track track = TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.HIDDEN);
        track.setPublishedAt(Instant.parse("2025-05-05T00:00:00Z"));   // was published before
        stubTrack(track);

        service.publish(USER, TRACK_ID);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void publishingAnAlreadyPublishedTrackChangesNothing() {
        Track track = stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        Instant publishedAt = track.getPublishedAt();

        TrackResponse response = service.publish(USER, TRACK_ID);

        assertEquals(ContentStatus.PUBLISHED, response.status());
        assertEquals(publishedAt, track.getPublishedAt());
        verify(trackRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aTakenDownTrackCannotBePublishedByItsOwner() {
        Track track = stubOwnTrack(ContentStatus.TAKEN_DOWN, AudioStatus.READY);

        assertCode(ContentErrorCode.TAKEN_DOWN, () -> service.publish(USER, TRACK_ID));

        assertEquals(ContentStatus.TAKEN_DOWN, track.getStatus());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void takenDownIsReportedBeforeAMissingAudio() {
        stubOwnTrack(ContentStatus.TAKEN_DOWN, AudioStatus.PENDING_UPLOAD);

        assertCode(ContentErrorCode.TAKEN_DOWN, () -> service.publish(USER, TRACK_ID));
    }

    @Test
    void ifTheEventCannotBeWrittenThePublicationFails() {
        Track track = TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.DRAFT);
        stubTrack(track);
        doThrow(new IllegalStateException("cannot serialize")).when(eventPublisher).publishTrackPublished(any(), any());

        assertThrows(IllegalStateException.class, () -> service.publish(USER, TRACK_ID));

        verify(trackRepository, never()).save(any());   // the save comes after the event: nothing is committed
    }

    // ------------------------------------------------------------------ unpublish

    @Test
    void unpublishHidesAPublishedTrack() {
        Track track = stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));

        TrackResponse response = service.unpublish(USER, TRACK_ID);

        assertEquals(ContentStatus.HIDDEN, track.getStatus());
        assertEquals(ContentStatus.HIDDEN, response.status());
        verify(trackRepository).save(track);
    }

    @Test
    void unpublishLeavesEveryOtherStatusAlone() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            Track track = TestData.track(TRACK_ID, ARTIST_ID, status);
            stubTrack(track);

            service.unpublish(USER, TRACK_ID);

            assertEquals(status, track.getStatus());
        }
        verify(trackRepository, never()).save(any());
    }

    @Test
    void aHiddenTrackCanBePublishedAgainByItsOwner() {
        Track track = stubTrack(TestData.publishedTrack(TRACK_ID, ARTIST_ID));

        service.unpublish(USER, TRACK_ID);
        service.publish(USER, TRACK_ID);

        assertEquals(ContentStatus.PUBLISHED, track.getStatus());
        verifyNoInteractions(eventPublisher);   // not the first publication
    }
}

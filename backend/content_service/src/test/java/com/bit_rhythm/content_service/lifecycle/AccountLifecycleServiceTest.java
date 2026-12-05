package com.bit_rhythm.content_service.lifecycle;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.history.PlayHistoryRepository;
import com.bit_rhythm.content_service.library.SavedAlbumRepository;
import com.bit_rhythm.content_service.library.TrackLike;
import com.bit_rhythm.content_service.library.TrackLikeRepository;
import com.bit_rhythm.content_service.playlist.Playlist;
import com.bit_rhythm.content_service.playlist.PlaylistRepository;
import com.bit_rhythm.content_service.playlist.PlaylistTrackRepository;
import com.bit_rhythm.content_service.playlist.PlaylistVisibility;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountLifecycleServiceTest {

    private static final long USER = 42L;
    private static final long ARTIST_ID = 7L;

    @Mock ProcessedEventRepository processedEventRepository;
    @Mock ArtistRepository artistRepository;
    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock PlaylistRepository playlistRepository;
    @Mock PlaylistTrackRepository playlistTrackRepository;
    @Mock TrackLikeRepository trackLikeRepository;
    @Mock SavedAlbumRepository savedAlbumRepository;
    @Mock PlayHistoryRepository playHistoryRepository;

    AccountLifecycleService service;

    @BeforeEach
    void setUp() {
        service = new AccountLifecycleService(processedEventRepository, artistRepository, trackRepository, albumRepository,
                playlistRepository, playlistTrackRepository, trackLikeRepository, savedAlbumRepository, playHistoryRepository);
        when(processedEventRepository.existsById(anyString())).thenReturn(false);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.empty());
        when(playlistRepository.findByOwnerUserId(anyLong())).thenReturn(List.of());
        when(trackLikeRepository.findByUserId(anyLong())).thenReturn(List.of());
    }

    private static AuthEvent event(String id, String type, Long userId) {
        return new AuthEvent(id, type, userId, "a@b.c", "name", Instant.parse("2026-11-08T10:15:30Z"));
    }

    private Artist stubArtist() {
        Artist artist = TestData.artist(ARTIST_ID, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(artist));
        return artist;
    }

    // ------------------------------------------------------------------ handle: idempotency

    @Test
    void aDuplicateEventIsIgnored() {
        when(processedEventRepository.existsById("user-deleted:42")).thenReturn(true);

        service.handle(event("user-deleted:42", "USER_DELETED", USER));

        verify(processedEventRepository, never()).saveAndFlush(any());
        verifyNoInteractions(playlistRepository, trackLikeRepository, savedAlbumRepository, playHistoryRepository, artistRepository, trackRepository);
    }

    @Test
    void anUnknownEventTypeIsIgnoredAndLeavesNoMarker() {
        service.handle(event("user-created:42", "USER_CREATED", USER));

        verify(processedEventRepository, never()).saveAndFlush(any());
        verify(processedEventRepository, never()).existsById(anyString());
        verifyNoInteractions(artistRepository, trackRepository, playlistRepository);
    }

    @Test
    void aNullEventTypeIsIgnored() {
        assertDoesNotThrow(() -> service.handle(event("x", null, USER)));

        verifyNoInteractions(processedEventRepository, artistRepository);
    }

    @Test
    void theMarkerIsWrittenBeforeTheWork() {
        stubArtist();
        when(trackRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of());
        when(albumRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of());

        service.handle(event("user-disabled:42", "USER_DISABLED", USER));

        ArgumentCaptor<ProcessedEvent> marker = ArgumentCaptor.forClass(ProcessedEvent.class);
        InOrder order = inOrder(processedEventRepository, artistRepository);
        order.verify(processedEventRepository).saveAndFlush(marker.capture());
        order.verify(artistRepository).findByOwnerUserId(USER);
        assertEquals("user-disabled:42", marker.getValue().getEventId());
    }

    @Test
    void ifTheMarkerCannotBeWrittenNothingElseHappens() {
        when(processedEventRepository.saveAndFlush(any(ProcessedEvent.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThrows(DataIntegrityViolationException.class, () -> service.handle(event("user-deleted:42", "USER_DELETED", USER)));

        verifyNoInteractions(playlistRepository, trackLikeRepository, savedAlbumRepository, playHistoryRepository);
    }

    @Test
    void anEventDeliveredTwiceIsHandledOnce() {
        when(processedEventRepository.existsById("user-deleted:42")).thenReturn(false, true);

        service.handle(event("user-deleted:42", "USER_DELETED", USER));
        service.handle(event("user-deleted:42", "USER_DELETED", USER));

        verify(processedEventRepository, times(1)).saveAndFlush(any(ProcessedEvent.class));
        verify(playHistoryRepository, times(1)).deleteAllOfUser(USER);
    }

    // ------------------------------------------------------------------ USER_DISABLED

    @Test
    void aDisabledArtistsPublishedMusicIsHiddenNotTakenDown() {
        stubArtist();
        Track published = TestData.track(1L, ARTIST_ID, ContentStatus.PUBLISHED);
        Album album = TestData.album(2L, ARTIST_ID, ContentStatus.PUBLISHED);
        when(trackRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of(published));
        when(albumRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of(album));

        service.handle(event("user-disabled:42", "USER_DISABLED", USER));

        assertEquals(ContentStatus.HIDDEN, published.getStatus());
        assertEquals(ContentStatus.HIDDEN, album.getStatus());
    }

    @Test
    void onlyPublishedItemsAreHiddenOtherStatusesStayAsTheyAre() {
        stubArtist();
        Track draft = TestData.track(1L, ARTIST_ID, ContentStatus.DRAFT);
        Track hidden = TestData.track(2L, ARTIST_ID, ContentStatus.HIDDEN);
        Track takenDown = TestData.track(3L, ARTIST_ID, ContentStatus.TAKEN_DOWN);   // moderation decision must survive
        Album draftAlbum = TestData.album(4L, ARTIST_ID, ContentStatus.DRAFT);
        Album takenDownAlbum = TestData.album(5L, ARTIST_ID, ContentStatus.TAKEN_DOWN);
        when(trackRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of(draft, hidden, takenDown));
        when(albumRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of(draftAlbum, takenDownAlbum));

        service.handle(event("user-disabled:42", "USER_DISABLED", USER));

        assertEquals(ContentStatus.DRAFT, draft.getStatus());
        assertEquals(ContentStatus.HIDDEN, hidden.getStatus());
        assertEquals(ContentStatus.TAKEN_DOWN, takenDown.getStatus());
        assertEquals(ContentStatus.DRAFT, draftAlbum.getStatus());
        assertEquals(ContentStatus.TAKEN_DOWN, takenDownAlbum.getStatus());
    }

    @Test
    void disablingAUserWithoutAnArtistPageDoesNothingToTheCatalog() {
        service.handle(event("user-disabled:42", "USER_DISABLED", USER));

        verifyNoInteractions(trackRepository, albumRepository);
    }

    @Test
    void disablingAUserKeepsPlaylistsLikesAndHistory() {
        stubArtist();
        when(trackRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of());
        when(albumRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of());

        service.handle(event("user-disabled:42", "USER_DISABLED", USER));

        verifyNoInteractions(playlistRepository, playlistTrackRepository, trackLikeRepository, savedAlbumRepository, playHistoryRepository);
    }

    // ------------------------------------------------------------------ USER_DELETED

    @Test
    void aDeletedUsersPlaylistsLikesSavedAlbumsAndHistoryAreRemoved() {
        Playlist p1 = TestData.playlist(1L, USER, PlaylistVisibility.PUBLIC, 3);
        Playlist p2 = TestData.playlist(2L, USER, PlaylistVisibility.PRIVATE, 0);
        when(playlistRepository.findByOwnerUserId(USER)).thenReturn(List.of(p1, p2));

        service.handle(event("user-deleted:42", "USER_DELETED", USER));

        InOrder order = inOrder(playlistTrackRepository, playlistRepository);
        order.verify(playlistTrackRepository).deleteAllOfPlaylist(1L);   // entries before the playlists
        order.verify(playlistTrackRepository).deleteAllOfPlaylist(2L);
        order.verify(playlistRepository).deleteAll(List.of(p1, p2));
        verify(trackLikeRepository).deleteAllOfUser(USER);
        verify(savedAlbumRepository).deleteAllOfUser(USER);
        verify(playHistoryRepository).deleteAllOfUser(USER);
    }

    @Test
    void likeCountersAreCorrectedBeforeTheLikesAreDeleted() {
        TrackLike l1 = new TrackLike(USER, 11L);
        TrackLike l2 = new TrackLike(USER, 12L);
        when(trackLikeRepository.findByUserId(USER)).thenReturn(List.of(l1, l2));

        service.handle(event("user-deleted:42", "USER_DELETED", USER));

        InOrder order = inOrder(trackRepository, trackLikeRepository);
        order.verify(trackRepository).addLikes(11L, -1);
        order.verify(trackRepository).addLikes(12L, -1);
        order.verify(trackLikeRepository).deleteAllOfUser(USER);
    }

    @Test
    void aUserWithNothingToEraseIsHandledWithoutErrors() {
        assertDoesNotThrow(() -> service.handle(event("user-deleted:42", "USER_DELETED", USER)));

        verify(trackRepository, never()).addLikes(anyLong(), anyLong());
        verify(playlistTrackRepository, never()).deleteAllOfPlaylist(anyLong());
        verify(trackLikeRepository).deleteAllOfUser(USER);
        verify(processedEventRepository).saveAndFlush(any(ProcessedEvent.class));
    }

    @Test
    void aDeletedArtistsMusicIsHiddenNotDeleted() {
        stubArtist();
        Track published = TestData.track(1L, ARTIST_ID, ContentStatus.PUBLISHED);
        Track draft = TestData.track(2L, ARTIST_ID, ContentStatus.DRAFT);
        Album album = TestData.album(3L, ARTIST_ID, ContentStatus.PUBLISHED);
        when(trackRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of(published, draft));
        when(albumRepository.findByArtistId(ARTIST_ID)).thenReturn(List.of(album));

        service.handle(event("user-deleted:42", "USER_DELETED", USER));

        assertEquals(ContentStatus.HIDDEN, published.getStatus());
        assertEquals(ContentStatus.DRAFT, draft.getStatus());
        assertEquals(ContentStatus.HIDDEN, album.getStatus());
        verify(trackRepository, never()).delete(any());
        verify(trackRepository, never()).deleteById(any());
        verify(albumRepository, never()).delete(any());
        verify(artistRepository, never()).delete(any());
    }

    @Test
    void aDeletedUserWithoutAnArtistPageLeavesTheCatalogAlone() {
        service.handle(event("user-deleted:42", "USER_DELETED", USER));

        verifyNoInteractions(albumRepository);
        verify(trackRepository, never()).findByArtistId(anyLong());
    }

    @Test
    void aFailureWhileErasingPropagatesSoTheTransactionRollsBackAndTheEventIsRetried() {
        doThrow(new IllegalStateException("db down")).when(playHistoryRepository).deleteAllOfUser(USER);

        assertThrows(IllegalStateException.class, () -> service.handle(event("user-deleted:42", "USER_DELETED", USER)));
    }
}

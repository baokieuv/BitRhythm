package com.bit_rhythm.content_service.playlist;

import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.block.BlockRepository;
import com.bit_rhythm.content_service.common.Constant;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.common.utils.SqlLoader;
import com.bit_rhythm.content_service.playlist.dto.PlaylistRequest;
import com.bit_rhythm.content_service.playlist.dto.PlaylistResponse;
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
import org.mockito.ArgumentMatchers;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlaylistServiceTest {

    private static final long OWNER = 1L;
    private static final long STRANGER = 2L;
    private static final long PLAYLIST_ID = 100L;
    private static final long TRACK_ID = 500L;
    private static final long ARTIST_ID = 10L;
    private static final long ARTIST_OWNER_USER = 42L;

    @Mock PlaylistRepository playlistRepository;
    @Mock PlaylistTrackRepository playlistTrackRepository;
    @Mock NamedParameterJdbcTemplate jdbcTemplate;
    @Mock TrackRepository trackRepository;
    @Mock TrackService trackService;
    @Mock ArtistRepository artistRepository;
    @Mock BlockRepository blockRepository;
    @Mock SqlLoader sqlLoader;

    PlaylistService service;

    @BeforeEach
    void setUp() {
        service = new PlaylistService(playlistRepository, playlistTrackRepository, jdbcTemplate,
                TestData.transactionTemplate(), trackRepository, trackService, artistRepository, blockRepository,
                TestData.properties(), sqlLoader);
        when(playlistRepository.save(any(Playlist.class))).thenAnswer(i -> i.getArgument(0));
        when(artistRepository.findById(ARTIST_ID)).thenReturn(Optional.of(TestData.artist(ARTIST_ID, ARTIST_OWNER_USER)));
        when(sqlLoader.load(Constant.SqlPath.GET_PLAYLIST_TRACKS)).thenReturn("SELECT-TRACKS");
        when(sqlLoader.load(Constant.SqlPath.UPDATE_POSITION_SQL)).thenReturn("UPDATE-POSITION");
        when(trackService.toResponses(anyList(), any())).thenReturn(List.of());
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private static PlaylistRequest request(String name, PlaylistVisibility visibility) {
        return new PlaylistRequest(name, "desc", visibility);
    }

    private Playlist stubPlaylist(long ownerUserId, PlaylistVisibility visibility, int trackCount) {
        Playlist playlist = TestData.playlist(PLAYLIST_ID, ownerUserId, visibility, trackCount);
        when(playlistRepository.findById(PLAYLIST_ID)).thenReturn(Optional.of(playlist));
        return playlist;
    }

    private Track stubTrack(long id, ContentStatus status) {
        Track track = TestData.track(id, ARTIST_ID, status);
        when(trackRepository.findById(id)).thenReturn(Optional.of(track));
        return track;
    }

    private PlaylistTrack entry(long id, long trackId, int position) {
        PlaylistTrack pt = new PlaylistTrack(PLAYLIST_ID, trackId, position);
        pt.setId(id);
        return pt;
    }

    // ------------------------------------------------------------------ create

    @Test
    void createSavesAnEmptyPlaylistOwnedByTheCaller() {
        when(playlistRepository.countByOwnerUserId(OWNER)).thenReturn(0);

        PlaylistResponse response = service.create(OWNER, request("Road trip", PlaylistVisibility.PUBLIC));

        ArgumentCaptor<Playlist> saved = ArgumentCaptor.forClass(Playlist.class);
        verify(playlistRepository).save(saved.capture());
        assertEquals(OWNER, saved.getValue().getOwnerUserId());
        assertEquals("Road trip", response.name());
        assertEquals("desc", response.description());
        assertEquals(PlaylistVisibility.PUBLIC, response.visibility());
        assertEquals(0, response.trackCount());
        assertEquals(OWNER, response.ownerUserId());
    }

    @Test
    void createIsAllowedJustBelowThePlaylistLimit() {
        when(playlistRepository.countByOwnerUserId(OWNER)).thenReturn(19);

        assertDoesNotThrow(() -> service.create(OWNER, request("20th", PlaylistVisibility.PRIVATE)));
        verify(playlistRepository).save(any(Playlist.class));
    }

    @Test
    void createIsRefusedAtThePlaylistLimit() {
        when(playlistRepository.countByOwnerUserId(OWNER)).thenReturn(20);

        assertCode(ContentErrorCode.PLAYLIST_LIMIT_REACHED, () -> service.create(OWNER, request("21st", PlaylistVisibility.PRIVATE)));
        verify(playlistRepository, never()).save(any());
    }

    @Test
    void createIsRefusedOverThePlaylistLimit() {
        when(playlistRepository.countByOwnerUserId(OWNER)).thenReturn(50);

        assertCode(ContentErrorCode.PLAYLIST_LIMIT_REACHED, () -> service.create(OWNER, request("x", PlaylistVisibility.PRIVATE)));
    }

    // ------------------------------------------------------------------ get

    @Test
    void theOwnerSeesAPrivatePlaylistWithoutABlockLookup() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 3);

        PlaylistResponse response = service.get(PLAYLIST_ID, OWNER);

        assertEquals(PLAYLIST_ID, response.id());
        assertEquals(3, response.trackCount());
        verifyNoInteractions(blockRepository);
    }

    @Test
    void aStrangerSeesAPublicPlaylist() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER, STRANGER)).thenReturn(false);

        assertEquals(PLAYLIST_ID, service.get(PLAYLIST_ID, STRANGER).id());
    }

    @Test
    void aPrivatePlaylistOfSomebodyElseIsNotFound() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.get(PLAYLIST_ID, STRANGER));
        verifyNoInteractions(blockRepository);   // the cheap check runs first
    }

    @Test
    void aPublicPlaylistOfSomebodyWhoBlockedTheViewerIsNotFound() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER, STRANGER)).thenReturn(true);

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.get(PLAYLIST_ID, STRANGER));
    }

    @Test
    void anUnknownPlaylistIsNotFound() {
        when(playlistRepository.findById(999L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.get(999L, OWNER));
    }

    // ------------------------------------------------------------------ update

    @Test
    void theOwnerCanChangeNameDescriptionAndVisibility() {
        Playlist playlist = stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 2);

        PlaylistResponse response = service.update(OWNER, PLAYLIST_ID,
                new PlaylistRequest("New name", "new desc", PlaylistVisibility.PUBLIC));

        assertEquals("New name", playlist.getName());
        assertEquals("new desc", playlist.getDescription());
        assertEquals(PlaylistVisibility.PUBLIC, playlist.getVisibility());
        assertEquals("New name", response.name());
        assertEquals(2, response.trackCount());   // untouched
    }

    @Test
    void onlyTheOwnerCanChangeAPublicPlaylist() {
        Playlist playlist = stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);

        assertCode(ContentErrorCode.NOT_OWNER, () -> service.update(STRANGER, PLAYLIST_ID, request("hack", PlaylistVisibility.PUBLIC)));
        assertEquals("Playlist " + PLAYLIST_ID, playlist.getName());
    }

    @Test
    void aStrangerCannotEvenLearnThatAPrivatePlaylistExistsWhenWriting() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.update(STRANGER, PLAYLIST_ID, request("hack", PlaylistVisibility.PUBLIC)));
    }

    @Test
    void updatingAnUnknownPlaylistIsNotFound() {
        when(playlistRepository.findById(999L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.update(OWNER, 999L, request("x", PlaylistVisibility.PUBLIC)));
    }

    // ------------------------------------------------------------------ delete

    @Test
    void deletingAPlaylistRemovesItsTracksFirstThenThePlaylist() {
        Playlist playlist = stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 4);

        service.delete(OWNER, PLAYLIST_ID);

        InOrder order = inOrder(playlistTrackRepository, playlistRepository);
        order.verify(playlistTrackRepository).deleteAllOfPlaylist(PLAYLIST_ID);
        order.verify(playlistRepository).delete(playlist);
    }

    @Test
    void aStrangerCannotDeleteAPlaylist() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);

        assertCode(ContentErrorCode.NOT_OWNER, () -> service.delete(STRANGER, PLAYLIST_ID));
        verify(playlistRepository, never()).delete(any());
        verify(playlistTrackRepository, never()).deleteAllOfPlaylist(anyLong());
    }

    @Test
    void deletingAnUnknownPlaylistIsNotFound() {
        when(playlistRepository.findById(999L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.delete(OWNER, 999L));
    }

    // ------------------------------------------------------------------ mine

    private List<Playlist> playlists(long fromId, long toIdInclusive) {
        List<Playlist> list = new ArrayList<>();
        for (long id = fromId; id >= toIdInclusive; id--) {
            list.add(TestData.playlist(id, OWNER, PlaylistVisibility.PRIVATE, 0));
        }
        return list;
    }

    @Test
    void minePagesNewestFirstAndGivesACursorWhenThereIsMore() {
        when(playlistRepository.findByOwnerUserIdAndIdLessThanOrderByIdDesc(eq(OWNER), eq(Long.MAX_VALUE), any(Pageable.class)))
                .thenReturn(playlists(30, 28));   // size 2 -> repository asked for 3 rows

        CursorPage<PlaylistResponse> page = service.mine(OWNER, null, 2);

        assertEquals(List.of(30L, 29L), page.items().stream().map(PlaylistResponse::id).toList());
        assertEquals(29L, page.nextCursor());
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(playlistRepository).findByOwnerUserIdAndIdLessThanOrderByIdDesc(eq(OWNER), eq(Long.MAX_VALUE), pageable.capture());
        assertEquals(3, pageable.getValue().getPageSize());
    }

    @Test
    void mineHasNoCursorOnTheLastPage() {
        when(playlistRepository.findByOwnerUserIdAndIdLessThanOrderByIdDesc(eq(OWNER), eq(29L), any(Pageable.class)))
                .thenReturn(playlists(28, 27));

        CursorPage<PlaylistResponse> page = service.mine(OWNER, 29L, 2);

        assertEquals(2, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void mineWithNoPlaylistsIsAnEmptyPage() {
        when(playlistRepository.findByOwnerUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        CursorPage<PlaylistResponse> page = service.mine(OWNER, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
    }

    @Test
    void mineClampsTheSizeToTheConfiguredMaximum() {
        when(playlistRepository.findByOwnerUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.mine(OWNER, null, 10_000);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(playlistRepository).findByOwnerUserIdAndIdLessThanOrderByIdDesc(any(), any(), pageable.capture());
        assertEquals(51, pageable.getValue().getPageSize());   // 50 + 1
    }

    @Test
    void mineTreatsAZeroOrNegativeSizeAsOne() {
        when(playlistRepository.findByOwnerUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.mine(OWNER, null, 0);
        service.mine(OWNER, null, -5);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(playlistRepository, times(2)).findByOwnerUserIdAndIdLessThanOrderByIdDesc(any(), any(), pageable.capture());
        pageable.getAllValues().forEach(p -> assertEquals(2, p.getPageSize()));   // 1 + 1
    }

    // ------------------------------------------------------------------ tracks (page)

    private void stubPositions(PlaylistService.PositionedTrackId... rows) {
        when(jdbcTemplate.query(eq("SELECT-TRACKS"), any(SqlParameterSource.class),
                ArgumentMatchers.<RowMapper<PlaylistService.PositionedTrackId>>any())).thenReturn(List.of(rows));
    }

    @Test
    void tracksOfAPrivatePlaylistOfSomebodyElseAreNotFound() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 1);

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.tracks(PLAYLIST_ID, STRANGER, null, 20));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void tracksOfAnUnknownPlaylistAreNotFound() {
        when(playlistRepository.findById(999L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.tracks(999L, OWNER, null, 20));
    }

    @Test
    void tracksPageUsesThePositionAsTheCursor() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 3);
        Track t1 = TestData.publishedTrack(11L, ARTIST_ID);
        Track t2 = TestData.publishedTrack(12L, ARTIST_ID);
        Track t3 = TestData.publishedTrack(13L, ARTIST_ID);
        // positions are NOT 1,2,3: a hidden track in between keeps its position, so the cursor is the position, not a row count
        stubPositions(new PlaylistService.PositionedTrackId(1, 11L), new PlaylistService.PositionedTrackId(4, 12L),
                new PlaylistService.PositionedTrackId(7, 13L));
        when(trackRepository.findAllById(anyList())).thenReturn(List.of(t3, t1, t2));   // DB order is not the playlist order

        CursorPage<TrackResponse> page = service.tracks(PLAYLIST_ID, OWNER, null, 2);

        assertEquals(4L, page.nextCursor());   // position of the last row returned, not of the extra one
        ArgumentCaptor<List<Track>> built = listCaptor();
        verify(trackService).toResponses(built.capture(), eq(OWNER));
        assertEquals(List.of(11L, 12L), built.getValue().stream().map(Track::getId).toList());   // playlist order, extra row dropped
    }

    @Test
    void tracksFirstPageStartsAfterPositionZeroAndAsksForOneExtraRow() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubPositions();

        service.tracks(PLAYLIST_ID, OWNER, null, 20);

        ArgumentCaptor<SqlParameterSource> params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).query(eq("SELECT-TRACKS"), params.capture(), ArgumentMatchers.<RowMapper<PlaylistService.PositionedTrackId>>any());
        MapSqlParameterSource p = (MapSqlParameterSource) params.getValue();
        assertEquals(0L, p.getValue("cursor"));
        assertEquals(21, p.getValue("limit"));
        assertEquals(PLAYLIST_ID, p.getValue("playlistId"));
        assertEquals(OWNER, p.getValue("viewerId"));
    }

    @Test
    void tracksPassesTheGivenCursorAndClampsTheSize() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubPositions();

        service.tracks(PLAYLIST_ID, OWNER, 17L, 9999);

        ArgumentCaptor<SqlParameterSource> params = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).query(eq("SELECT-TRACKS"), params.capture(), ArgumentMatchers.<RowMapper<PlaylistService.PositionedTrackId>>any());
        MapSqlParameterSource p = (MapSqlParameterSource) params.getValue();
        assertEquals(17L, p.getValue("cursor"));
        assertEquals(51, p.getValue("limit"));
    }

    @Test
    void tracksLastPageHasNoCursor() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 1);
        stubPositions(new PlaylistService.PositionedTrackId(1, 11L));
        when(trackRepository.findAllById(anyList())).thenReturn(List.of(TestData.publishedTrack(11L, ARTIST_ID)));

        CursorPage<TrackResponse> page = service.tracks(PLAYLIST_ID, OWNER, null, 20);

        assertNull(page.nextCursor());
    }

    @Test
    void tracksThatDisappearedBetweenTheTwoQueriesAreSkipped() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 2);
        stubPositions(new PlaylistService.PositionedTrackId(1, 11L), new PlaylistService.PositionedTrackId(2, 12L));
        when(trackRepository.findAllById(anyList())).thenReturn(List.of(TestData.publishedTrack(12L, ARTIST_ID)));   // 11 is gone

        service.tracks(PLAYLIST_ID, OWNER, null, 20);

        ArgumentCaptor<List<Track>> built = listCaptor();
        verify(trackService).toResponses(built.capture(), eq(OWNER));
        assertEquals(List.of(12L), built.getValue().stream().map(Track::getId).toList());
    }

    @Test
    void anEmptyPlaylistGivesAnEmptyPage() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubPositions();
        when(trackRepository.findAllById(anyList())).thenReturn(List.of());

        CursorPage<TrackResponse> page = service.tracks(PLAYLIST_ID, OWNER, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
    }

    @Test
    void aStrangerCanListTheTracksOfAPublicPlaylist() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);
        stubPositions();

        assertDoesNotThrow(() -> service.tracks(PLAYLIST_ID, STRANGER, null, 20));
    }

    // ------------------------------------------------------------------ addTrack

    @Test
    void addingATrackAppendsAtTheEndAndCountsIt() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 3);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        when(playlistTrackRepository.existsByPlaylistIdAndTrackId(PLAYLIST_ID, TRACK_ID)).thenReturn(false);
        when(playlistTrackRepository.maxPosition(PLAYLIST_ID)).thenReturn(7);   // positions may have gaps after removals

        service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID);

        ArgumentCaptor<PlaylistTrack> saved = ArgumentCaptor.forClass(PlaylistTrack.class);
        verify(playlistTrackRepository).save(saved.capture());
        assertEquals(PLAYLIST_ID, saved.getValue().getPlaylistId());
        assertEquals(TRACK_ID, saved.getValue().getTrackId());
        assertEquals(8, saved.getValue().getPosition());
        verify(playlistRepository).addTracks(PLAYLIST_ID, 1);
    }

    @Test
    void theFirstTrackOfAnEmptyPlaylistGetsPositionOne() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        when(playlistTrackRepository.maxPosition(PLAYLIST_ID)).thenReturn(0);

        service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID);

        ArgumentCaptor<PlaylistTrack> saved = ArgumentCaptor.forClass(PlaylistTrack.class);
        verify(playlistTrackRepository).save(saved.capture());
        assertEquals(1, saved.getValue().getPosition());
    }

    @Test
    void addingTheSameTrackTwiceIsRefused() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 1);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        when(playlistTrackRepository.existsByPlaylistIdAndTrackId(PLAYLIST_ID, TRACK_ID)).thenReturn(true);

        assertCode(ContentErrorCode.TRACK_ALREADY_IN_PLAYLIST, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
        verify(playlistTrackRepository, never()).save(any());
        verify(playlistRepository, never()).addTracks(anyLong(), anyInt());
    }

    @Test
    void aFullPlaylistRefusesMoreTracks() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 500);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);

        assertCode(ContentErrorCode.PLAYLIST_FULL, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
        verify(playlistTrackRepository, never()).save(any());
    }

    @Test
    void aPlaylistWithOneFreeSlotStillAcceptsATrack() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 499);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);

        assertDoesNotThrow(() -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
        verify(playlistRepository).addTracks(PLAYLIST_ID, 1);
    }

    @Test
    void theFullCheckUsesTheConfiguredLimit() {
        service = new PlaylistService(playlistRepository, playlistTrackRepository, jdbcTemplate, TestData.transactionTemplate(),
                trackRepository, trackService, artistRepository, blockRepository, TestData.properties(2, 20), sqlLoader);
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 2);

        assertCode(ContentErrorCode.PLAYLIST_FULL, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
    }

    @Test
    void addingAnUnpublishedTrackIsRefused() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            stubTrack(TRACK_ID, status);

            assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
        }
        verify(playlistTrackRepository, never()).save(any());
    }

    @Test
    void addingAnUnknownTrackIsNotFound() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        when(trackRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.addTrack(OWNER, PLAYLIST_ID, 404L));
    }

    @Test
    void addingATrackOfAnArtistWhoBlockedTheUserIsNotFound() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        // PlaylistService asks existsByBlockerIdAndBlockedId(userId, artistOwnerUserId): the ARTIST's block of the user
        when(blockRepository.existsByBlockerIdAndBlockedId(ARTIST_OWNER_USER, OWNER)).thenReturn(true);

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
        verify(playlistTrackRepository, never()).save(any());
    }

    @Test
    void addingATrackWhoseArtistRowIsMissingStillWorks() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        Track orphan = TestData.publishedTrack(TRACK_ID, 77L);   // artist 77 does not exist
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(orphan));
        when(artistRepository.findById(77L)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
        verify(blockRepository, never()).existsByBlockerIdAndBlockedId(any(), any());
    }

    @Test
    void onlyTheOwnerCanAddTracks() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);

        assertCode(ContentErrorCode.NOT_OWNER, () -> service.addTrack(STRANGER, PLAYLIST_ID, TRACK_ID));
        verify(playlistTrackRepository, never()).save(any());
    }

    @Test
    void addingToAPrivatePlaylistOfSomebodyElseIsNotFound() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.addTrack(STRANGER, PLAYLIST_ID, TRACK_ID));
    }

    @Test
    void whenTwoRequestsRaceTheLoserGetsAlreadyInPlaylist() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        // first check: not there yet; the unique key then fails; second check (after the failure): the winner's row is there
        when(playlistTrackRepository.existsByPlaylistIdAndTrackId(PLAYLIST_ID, TRACK_ID)).thenReturn(false, true);
        when(playlistTrackRepository.save(any(PlaylistTrack.class))).thenThrow(new DataIntegrityViolationException("uk_playlist_track"));

        assertCode(ContentErrorCode.TRACK_ALREADY_IN_PLAYLIST, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
    }

    @Test
    void aConstraintViolationThatIsNotTheDuplicateIsNotHidden() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        when(playlistTrackRepository.existsByPlaylistIdAndTrackId(PLAYLIST_ID, TRACK_ID)).thenReturn(false, false);
        when(playlistTrackRepository.save(any(PlaylistTrack.class))).thenThrow(new DataIntegrityViolationException("something else"));

        assertThrows(DataIntegrityViolationException.class, () -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
    }

    // ------------------------------------------------------------------ removeTrack

    @Test
    void removingATrackCorrectsTheCounterOnlyWhenARowWasDeleted() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 2);
        when(playlistTrackRepository.deletePair(PLAYLIST_ID, TRACK_ID)).thenReturn(1);

        service.removeTrack(OWNER, PLAYLIST_ID, TRACK_ID);

        verify(playlistRepository).addTracks(PLAYLIST_ID, -1);
    }

    @Test
    void removingATrackThatIsNotInThePlaylistLeavesTheCounterAlone() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 2);
        when(playlistTrackRepository.deletePair(PLAYLIST_ID, TRACK_ID)).thenReturn(0);

        assertDoesNotThrow(() -> service.removeTrack(OWNER, PLAYLIST_ID, TRACK_ID));

        verify(playlistRepository, never()).addTracks(anyLong(), anyInt());
    }

    @Test
    void onlyTheOwnerCanRemoveTracks() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 1);

        assertCode(ContentErrorCode.NOT_OWNER, () -> service.removeTrack(STRANGER, PLAYLIST_ID, TRACK_ID));
        verify(playlistTrackRepository, never()).deletePair(anyLong(), anyLong());
    }

    // ------------------------------------------------------------------ reorder

    private void stubExisting(PlaylistTrack... entries) {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, entries.length);
        when(playlistTrackRepository.findByPlaylistIdOrderByPositionAsc(PLAYLIST_ID)).thenReturn(List.of(entries));
    }

    @Test
    void reorderRewritesOnlyThePositionsThatChanged() {
        stubExisting(entry(1, 11L, 1), entry(2, 12L, 2), entry(3, 13L, 3));

        service.reorder(OWNER, PLAYLIST_ID, List.of(11L, 13L, 12L));   // 11 stays at 1; 12 and 13 swap

        ArgumentCaptor<SqlParameterSource[]> batch = ArgumentCaptor.forClass(SqlParameterSource[].class);
        verify(jdbcTemplate).batchUpdate(anyString(), batch.capture());
        SqlParameterSource[] updates = batch.getValue();
        assertEquals(2, updates.length);
        assertEquals(3L, updates[0].getValue("id"));       // row of track 13 ...
        assertEquals(2, updates[0].getValue("position"));  // ... moves to 2
        assertEquals(2L, updates[1].getValue("id"));
        assertEquals(3, updates[1].getValue("position"));
    }

    // KNOWN-BUG?: PlaylistService.reorder passes Constant.SqlPath.UPDATE_POSITION_SQL (the file NAME "update_position.sql") to
    // jdbcTemplate.batchUpdate instead of sqlLoader.load(...) - the database would be asked to run "update_position.sql" as SQL.
    @Test
    void reorderRunsTheSqlLoadedFromTheUpdatePositionFile() {
        stubExisting(entry(1, 11L, 1), entry(2, 12L, 2));

        service.reorder(OWNER, PLAYLIST_ID, List.of(12L, 11L));

        verify(jdbcTemplate).batchUpdate(eq("UPDATE-POSITION"), any(SqlParameterSource[].class));
    }

    @Test
    void reorderWithTheSameOrderWritesNothing() {
        stubExisting(entry(1, 11L, 1), entry(2, 12L, 2));

        service.reorder(OWNER, PLAYLIST_ID, List.of(11L, 12L));

        verify(jdbcTemplate, never()).batchUpdate(anyString(), any(SqlParameterSource[].class));
    }

    @Test
    void reorderOfAnEmptyPlaylistWithAnEmptyListIsANoOp() {
        stubExisting();

        assertDoesNotThrow(() -> service.reorder(OWNER, PLAYLIST_ID, List.of()));
        verify(jdbcTemplate, never()).batchUpdate(anyString(), any(SqlParameterSource[].class));
    }

    @Test
    void reorderNeedsExactlyTheTracksOfThePlaylist() {
        stubExisting(entry(1, 11L, 1), entry(2, 12L, 2));

        assertCode(ContentErrorCode.INVALID_TRACK_ORDER, () -> service.reorder(OWNER, PLAYLIST_ID, List.of(11L)));            // missing one
        assertCode(ContentErrorCode.INVALID_TRACK_ORDER, () -> service.reorder(OWNER, PLAYLIST_ID, List.of(11L, 12L, 13L)));  // one too many
        assertCode(ContentErrorCode.INVALID_TRACK_ORDER, () -> service.reorder(OWNER, PLAYLIST_ID, List.of(11L, 99L)));       // a stranger
        verify(jdbcTemplate, never()).batchUpdate(anyString(), any(SqlParameterSource[].class));
    }

    @Test
    void reorderRefusesADuplicatedId() {
        stubExisting(entry(1, 11L, 1), entry(2, 12L, 2));

        assertCode(ContentErrorCode.INVALID_TRACK_ORDER, () -> service.reorder(OWNER, PLAYLIST_ID, List.of(11L, 11L)));
        verify(jdbcTemplate, never()).batchUpdate(anyString(), any(SqlParameterSource[].class));
    }

    @Test
    void reorderRefusesANullList() {
        stubExisting(entry(1, 11L, 1));

        assertCode(ContentErrorCode.INVALID_TRACK_ORDER, () -> service.reorder(OWNER, PLAYLIST_ID, null));
    }

    @Test
    void reorderRefusesANullId() {
        stubExisting(entry(1, 11L, 1), entry(2, 12L, 2));
        List<Long> withNull = new ArrayList<>();
        withNull.add(11L);
        withNull.add(null);

        assertCode(ContentErrorCode.INVALID_TRACK_ORDER, () -> service.reorder(OWNER, PLAYLIST_ID, withNull));
    }

    @Test
    void onlyTheOwnerCanReorder() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);

        assertCode(ContentErrorCode.NOT_OWNER, () -> service.reorder(STRANGER, PLAYLIST_ID, List.of()));
    }

    private static String anyString() {
        return ArgumentMatchers.anyString();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<List<Track>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    // ------------------------------------------------------------------ block rules (the OWNER / ARTIST blocks the viewer)

    @Test
    void aViewerWhoBlockedThePlaylistOwnerStillSeesAPublicPlaylist() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 0);
        when(blockRepository.existsByBlockerIdAndBlockedId(STRANGER, OWNER)).thenReturn(true);   // the viewer's own block: irrelevant
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER, STRANGER)).thenReturn(false);

        assertEquals(PLAYLIST_ID, service.get(PLAYLIST_ID, STRANGER).id());
    }

    @Test
    void tracksOfAPublicPlaylistAreNotFoundForSomebodyTheOwnerBlocked() {
        stubPlaylist(OWNER, PlaylistVisibility.PUBLIC, 1);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER, STRANGER)).thenReturn(true);

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.tracks(PLAYLIST_ID, STRANGER, null, 20));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void aUserWhoBlockedTheArtistCanStillAddTheirTrack() {
        stubPlaylist(OWNER, PlaylistVisibility.PRIVATE, 0);
        stubTrack(TRACK_ID, ContentStatus.PUBLISHED);
        when(blockRepository.existsByBlockerIdAndBlockedId(OWNER, ARTIST_OWNER_USER)).thenReturn(true);   // the user's own block
        when(blockRepository.existsByBlockerIdAndBlockedId(ARTIST_OWNER_USER, OWNER)).thenReturn(false);

        assertDoesNotThrow(() -> service.addTrack(OWNER, PLAYLIST_ID, TRACK_ID));
    }
}

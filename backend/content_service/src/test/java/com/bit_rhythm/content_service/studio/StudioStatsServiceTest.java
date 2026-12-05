package com.bit_rhythm.content_service.studio;

import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistService;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.studio.dto.StudioStatsResponse;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
import com.bit_rhythm.content_service.track.TrackService;
import com.bit_rhythm.content_service.track.dto.TrackResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudioStatsServiceTest {

    private static final long USER = 7L;
    private static final long ARTIST_ID = 10L;

    @Mock ArtistService artistService;
    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock TrackService trackService;

    StudioStatsService service;
    Artist artist = TestData.artist(ARTIST_ID, USER);

    @BeforeEach
    void setUp() {
        service = new StudioStatsService(new StudioOwnership(artistService, trackRepository, albumRepository),
                trackRepository, trackService, albumRepository);
        when(artistService.requireOwnedBy(USER)).thenReturn(artist);
    }

    private static TrackRepository.ArtistTotals totals(long plays, long likes) {
        TrackRepository.ArtistTotals t = mock(TrackRepository.ArtistTotals.class);
        when(t.getPlays()).thenReturn(plays);
        when(t.getLikes()).thenReturn(likes);
        return t;
    }

    private static TrackResponse response(long id, String title, long plays, long likes) {
        return new TrackResponse(id, title, ARTIST_ID, "Artist", null, null, null, null, null, 100, false, plays, likes,
                ContentStatus.PUBLISHED, null, null, false);
    }

    @Test
    void statsNeedAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        ContentException ex = assertThrows(ContentException.class, () -> service.stats(USER));
        assertEquals(ContentErrorCode.ARTIST_PROFILE_REQUIRED, ex.getErrorCode());
    }

    @Test
    void statsAddUpTheCatalogOfTheArtist() {
        when(albumRepository.countByArtistIdAndStatus(ARTIST_ID, ContentStatus.PUBLISHED)).thenReturn(2L);
        when(trackRepository.countByArtistId(ARTIST_ID)).thenReturn(9L);
        when(trackRepository.countByArtistIdAndStatus(ARTIST_ID, ContentStatus.PUBLISHED)).thenReturn(6L);
        TrackRepository.ArtistTotals sums = totals(12_345L, 678L);
        when(trackRepository.totalsOfArtist(ARTIST_ID)).thenReturn(sums);
        when(trackRepository.findByArtistIdOrderByPlayCountDescIdDesc(eq(ARTIST_ID), any(Pageable.class)))
                .thenReturn(List.of(TestData.publishedTrack(1L, ARTIST_ID)));
        when(trackService.toResponses(anyList(), eq(USER))).thenReturn(List.of(response(1L, "Hit", 900, 40)));

        StudioStatsResponse stats = service.stats(USER);

        assertEquals(9, stats.tracks());
        assertEquals(6, stats.publishedTracks());
        assertEquals(2, stats.albums());
        assertEquals(12_345, stats.totalPlays());
        assertEquals(678, stats.totalLikes());
        assertEquals(List.of(new StudioStatsResponse.TrackStat(1L, "Hit", 900, 40)), stats.topTracks());
    }

    @Test
    void aNewArtistHasAllZeroStatsAndNoTopTracks() {
        TrackRepository.ArtistTotals zero = totals(0, 0);
        when(trackRepository.totalsOfArtist(ARTIST_ID)).thenReturn(zero);
        when(trackRepository.findByArtistIdOrderByPlayCountDescIdDesc(eq(ARTIST_ID), any(Pageable.class))).thenReturn(List.of());
        when(trackService.toResponses(anyList(), eq(USER))).thenReturn(List.of());

        StudioStatsResponse stats = service.stats(USER);

        assertEquals(0, stats.tracks());
        assertEquals(0, stats.publishedTracks());
        assertEquals(0, stats.albums());
        assertEquals(0, stats.totalPlays());
        assertEquals(0, stats.totalLikes());
        assertTrue(stats.topTracks().isEmpty());
    }

    @Test
    void theTopListHasAtMostFiveTracks() {
        TrackRepository.ArtistTotals zero = totals(0, 0);
        when(trackRepository.totalsOfArtist(ARTIST_ID)).thenReturn(zero);
        when(trackRepository.findByArtistIdOrderByPlayCountDescIdDesc(eq(ARTIST_ID), any(Pageable.class))).thenReturn(List.of());
        when(trackService.toResponses(anyList(), eq(USER))).thenReturn(List.of());

        service.stats(USER);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(trackRepository).findByArtistIdOrderByPlayCountDescIdDesc(eq(ARTIST_ID), pageable.capture());
        assertEquals(5, pageable.getValue().getPageSize());
    }

    @Test
    void theStatsOfTwoArtistsNeverMix() {
        Artist other = TestData.artist(11L, 8L);
        when(artistService.requireOwnedBy(8L)).thenReturn(other);
        TrackRepository.ArtistTotals zero = totals(0, 0);
        when(trackRepository.totalsOfArtist(anyLongValue())).thenReturn(zero);
        when(trackRepository.findByArtistIdOrderByPlayCountDescIdDesc(any(), any(Pageable.class))).thenReturn(List.of());
        when(trackService.toResponses(anyList(), any())).thenReturn(List.of());

        service.stats(8L);

        verify(trackRepository).countByArtistId(11L);
        verify(trackRepository, never()).countByArtistId(ARTIST_ID);
    }

    private static Long anyLongValue() {
        return org.mockito.ArgumentMatchers.anyLong();
    }
}

package com.bit_rhythm.content_service.search;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.block.BlockRepository;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.search.dto.SearchHit;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SearchServiceTest {

    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock ArtistRepository artistRepository;
    @Mock BlockRepository blockRepository;
    @Mock StorageClient storageClient;

    SearchService service;

    @BeforeEach
    void setUp() {
        service = new SearchService(trackRepository, albumRepository, artistRepository, blockRepository, storageClient, TestData.properties());
        when(storageClient.publicUrl(eq(TestData.COVER_BUCKET), anyString()))
                .thenAnswer(inv -> "URL:" + inv.getArgument(1));
    }

    // ------------------------------------------------------------------------------------------ toBooleanQuery

    @Test
    void booleanQueryKeepsTheCaseOfTheWordsAndAddsPlusAndStar() {
        assertEquals("+Hello* +World*", SearchService.toBooleanQuery("Hello, World!"));
    }

    @Test
    void booleanQueryOfASingleWord() {
        assertEquals("+love*", SearchService.toBooleanQuery("love"));
    }

    @Test
    void booleanQueryStripsEveryBooleanModeOperator() {
        assertEquals("+a* +b* +c* +d* +e*", SearchService.toBooleanQuery("+a -b ~c <d >e"));
        assertEquals("+x* +y*", SearchService.toBooleanQuery("(x) \"y\""));
        assertEquals("+foo* +bar*", SearchService.toBooleanQuery("@foo *bar*"));
    }

    @Test
    void booleanQueryOfOnlyOperatorsIsEmpty() {
        assertEquals("", SearchService.toBooleanQuery("+-~<>()\"@*"));
        assertEquals("", SearchService.toBooleanQuery("   "));
        assertEquals("", SearchService.toBooleanQuery(""));
    }

    @Test
    void booleanQueryKeepsVietnameseLettersAndDigits() {
        assertEquals("+Nhạc* +Việt* +2024*", SearchService.toBooleanQuery("Nhạc Việt 2024"));
    }

    @Test
    void booleanQueryKeepsCombiningMarks() {
        // decomposed "é" = e + U+0301 : the mark is part of the word
        assertEquals("+école*", SearchService.toBooleanQuery("école"));
    }

    @Test
    void booleanQueryUsesAtMostEightWords() {
        assertEquals("+w1* +w2* +w3* +w4* +w5* +w6* +w7* +w8*",
                SearchService.toBooleanQuery("w1 w2 w3 w4 w5 w6 w7 w8 w9 w10"));
    }

    @Test
    void booleanQuerySplitsOnPunctuationInsideAWord() {
        assertEquals("+rock* +n* +roll*", SearchService.toBooleanQuery("rock'n'roll"));
    }

    // ------------------------------------------------------------------------------------------ escapeLike

    @Test
    void escapeLikeEscapesTheBangFirstThenPercentAndUnderscore() {
        assertEquals("50!%!_off!!", SearchService.escapeLike("50%_off!"));
    }

    @Test
    void escapeLikeLeavesPlainTextAlone() {
        assertEquals("plain text", SearchService.escapeLike("plain text"));
    }

    @Test
    void escapeLikeDoesNotDoubleEscapeTheEscapesItAdds() {
        assertEquals("!!!%", SearchService.escapeLike("!%"));
    }

    // ------------------------------------------------------------------------------------------ query guard

    @Test
    void searchWithANullQueryIsEmptyWithoutTouchingTheRepositories() {
        CursorPage<SearchHit> page = service.search(null, SearchType.TRACK, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verifyNoInteractions(trackRepository, albumRepository, artistRepository);
    }

    @Test
    void searchWithAOneCharacterQueryIsEmpty() {
        assertTrue(service.search("a", SearchType.TRACK, null, 20).items().isEmpty());
        assertTrue(service.search("  a  ", SearchType.ALBUM, null, 20).items().isEmpty());
        verifyNoInteractions(trackRepository, albumRepository, artistRepository);
    }

    @Test
    void searchWithABlankQueryIsEmpty() {
        assertTrue(service.search("     ", SearchType.TRACK, null, 20).items().isEmpty());
        verifyNoInteractions(trackRepository);
    }

    @Test
    void searchMeasuresTheLengthAfterNfcNormalization() {
        // "e" + combining acute is ONE character after NFC: shorter than the minimum
        assertTrue(service.search("é", SearchType.TRACK, null, 20).items().isEmpty());
        verifyNoInteractions(trackRepository);
    }

    @Test
    void searchNormalizesDecomposedVietnameseToTheStoredForm() {
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of());

        service.search("Việt", SearchType.TRACK, null, 20);

        verify(trackRepository).searchPublished(eq("+Việt*"), anyLong(), anyInt());
    }

    @Test
    void searchWithAMinimumLengthQueryRuns() {
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of());

        service.search("ab", SearchType.TRACK, null, 20);

        verify(trackRepository).searchPublished(eq("+ab*"), anyLong(), anyInt());
    }

    @Test
    void searchCapsTheQueryAtOneHundredCharacters() {
        when(albumRepository.searchPublishedByTitlePrefix(anyString(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        service.search("x".repeat(150), SearchType.ALBUM, null, 20);

        verify(albumRepository).searchPublishedByTitlePrefix(eq("x".repeat(100)), anyLong(), any(Pageable.class));
    }

    @Test
    void searchTrimsTheQuery() {
        when(albumRepository.searchPublishedByTitlePrefix(anyString(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        service.search("  moon  ", SearchType.ALBUM, null, 20);

        verify(albumRepository).searchPublishedByTitlePrefix(eq("moon"), anyLong(), any(Pageable.class));
    }

    // ------------------------------------------------------------------------------------------ tracks

    @Test
    void searchWithANullTypeSearchesTracks() {
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of());

        service.search("love", null, null, 20);

        verify(trackRepository).searchPublished(eq("+love*"), eq(Long.MAX_VALUE), eq(21));
        verifyNoInteractions(albumRepository);
    }

    @Test
    void searchTracksQueryOfOnlyOperatorsIsEmptyWithoutAQuery() {
        CursorPage<SearchHit> page = service.search("+-", SearchType.TRACK, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verify(trackRepository, never()).searchPublished(anyString(), anyLong(), anyInt());
    }

    @Test
    void searchTracksPassesTheCursorAndClampsTheSize() {
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of());

        service.search("love", SearchType.TRACK, 500L, 0);
        service.search("love", SearchType.TRACK, 500L, -3);
        service.search("love", SearchType.TRACK, 500L, 1000);

        // 0 and -3 both clamp to 1 (+1 probe row = 2); 1000 clamps to 50 (+1 = 51)
        verify(trackRepository, org.mockito.Mockito.times(2)).searchPublished("+love*", 500L, 2);
        verify(trackRepository).searchPublished("+love*", 500L, 51);
    }

    @Test
    void searchTracksBuildsHitsWithArtistNameAndOwnCover() {
        Track track = TestData.publishedTrack(10L, 3L);
        track.setCoverKey("covers/1/own.jpg");
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of(track));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(3L, 99L)));

        CursorPage<SearchHit> page = service.search("track", SearchType.TRACK, null, 20);

        assertEquals(1, page.items().size());
        assertEquals(new SearchHit(SearchType.TRACK, 10L, "Track 10", "Artist 3", "URL:covers/1/own.jpg"), page.items().get(0));
        assertNull(page.nextCursor());
        verify(albumRepository, never()).findByIdIn(anyCollection());   // no album ids -> no album query
    }

    @Test
    void searchTracksFallsBackToTheAlbumCover() {
        Track track = TestData.publishedTrack(10L, 3L);
        track.setAlbumId(7L);
        Album album = TestData.album(7L, 3L, ContentStatus.PUBLISHED);
        album.setCoverKey("covers/1/album.jpg");
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of(track));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(3L, 99L)));
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of(album));

        SearchHit hit = service.search("track", SearchType.TRACK, null, 20).items().get(0);

        assertEquals("URL:covers/1/album.jpg", hit.coverUrl());
    }

    @Test
    void searchTracksWithoutAnyCoverHasANullCoverUrl() {
        Track track = TestData.publishedTrack(10L, 3L);
        track.setAlbumId(7L);
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of(track));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(3L, 99L)));
        when(albumRepository.findByIdIn(anyCollection())).thenReturn(List.of());   // album gone

        SearchHit hit = service.search("track", SearchType.TRACK, null, 20).items().get(0);

        assertNull(hit.coverUrl());
    }

    @Test
    void searchTracksWithAMissingArtistHasANullSubtitle() {
        Track track = TestData.publishedTrack(10L, 3L);
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of(track));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of());

        SearchHit hit = service.search("track", SearchType.TRACK, null, 20).items().get(0);

        assertNull(hit.subtitle());
    }

    @Test
    void searchTracksReturnsACursorAndDropsTheProbeRow() {
        Track t3 = TestData.publishedTrack(3L, 3L);
        Track t2 = TestData.publishedTrack(2L, 3L);
        Track t1 = TestData.publishedTrack(1L, 3L);
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of(t3, t2, t1));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(3L, 99L)));

        CursorPage<SearchHit> page = service.search("track", SearchType.TRACK, null, 2);

        assertEquals(List.of(3L, 2L), page.items().stream().map(SearchHit::id).toList());
        assertEquals(2L, page.nextCursor());
    }

    @Test
    void searchTracksWithNoResultsIsAnEmptyPage() {
        when(trackRepository.searchPublished(anyString(), anyLong(), anyInt())).thenReturn(List.of());

        CursorPage<SearchHit> page = service.search("nothing", SearchType.TRACK, null, 20);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        verifyNoInteractions(artistRepository);
    }

    // ------------------------------------------------------------------------------------------ albums

    @Test
    void searchAlbumsEscapesLikeWildcardsAndAsksForSizePlusOne() {
        when(albumRepository.searchPublishedByTitlePrefix(anyString(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        service.search("100%_sure", SearchType.ALBUM, 40L, 10);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(albumRepository).searchPublishedByTitlePrefix(eq("100!%!_sure"), eq(40L), pageable.capture());
        assertEquals(11, pageable.getValue().getPageSize());
        verifyNoInteractions(trackRepository);
    }

    @Test
    void searchAlbumsBuildsHitsAndACursor() {
        Album a2 = TestData.album(2L, 3L, ContentStatus.PUBLISHED);
        a2.setCoverKey("covers/1/a2.png");
        Album a1 = TestData.album(1L, 3L, ContentStatus.PUBLISHED);
        when(albumRepository.searchPublishedByTitlePrefix(anyString(), anyLong(), any(Pageable.class))).thenReturn(List.of(a2, a1));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(3L, 99L)));

        CursorPage<SearchHit> page = service.search("Album", SearchType.ALBUM, null, 1);

        assertEquals(1, page.items().size());
        assertEquals(new SearchHit(SearchType.ALBUM, 2L, "Album 2", "Artist 3", "URL:covers/1/a2.png"), page.items().get(0));
        assertEquals(2L, page.nextCursor());
    }

    @Test
    void searchAlbumsLastPageHasNoCursorAndNoCoverWhenNoneIsSet() {
        Album a1 = TestData.album(1L, 3L, ContentStatus.PUBLISHED);
        when(albumRepository.searchPublishedByTitlePrefix(anyString(), anyLong(), any(Pageable.class))).thenReturn(List.of(a1));
        when(artistRepository.findByIdIn(anyCollection())).thenReturn(List.of(TestData.artist(3L, 99L)));

        CursorPage<SearchHit> page = service.search("Album", SearchType.ALBUM, null, 20);

        assertNull(page.nextCursor());
        assertNull(page.items().get(0).coverUrl());
    }

    // ------------------------------------------------------------------------------------------ artists

    @Test
    void searchArtistsUsesAnEscapedPrefixAndBuildsHitsWithoutSubtitle() {
        Artist artist = TestData.artist(3L, 99L);
        artist.setImageKey("covers/99/me.webp");
        when(artistRepository.searchByNamePrefix(anyString(), anyLong(), any(Pageable.class))).thenReturn(List.of(artist));

        CursorPage<SearchHit> page = service.search("Art_ist", SearchType.ARTIST, null, 20);

        verify(artistRepository).searchByNamePrefix(eq("Art!_ist"), eq(Long.MAX_VALUE), any(Pageable.class));
        assertEquals(new SearchHit(SearchType.ARTIST, 3L, "Artist 3", null, "URL:covers/99/me.webp"), page.items().get(0));
        assertNull(page.nextCursor());
    }

    @Test
    void searchArtistsWithoutAnImageHasANullCoverUrl() {
        when(artistRepository.searchByNamePrefix(anyString(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(TestData.artist(3L, 99L)));

        assertNull(service.search("Artist", SearchType.ARTIST, null, 20).items().get(0).coverUrl());
    }

    @Test
    void searchArtistsReturnsACursorWhenThereIsAnotherPage() {
        when(artistRepository.searchByNamePrefix(anyString(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(TestData.artist(9L, 1L), TestData.artist(8L, 2L), TestData.artist(7L, 3L)));

        CursorPage<SearchHit> page = service.search("Artist", SearchType.ARTIST, null, 2);

        assertEquals(List.of(9L, 8L), page.items().stream().map(SearchHit::id).toList());
        assertEquals(8L, page.nextCursor());
    }
}

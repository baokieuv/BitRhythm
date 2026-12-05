package com.bit_rhythm.content_service.lyrics;

import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistService;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.lyrics.dto.CreditDto;
import com.bit_rhythm.content_service.lyrics.dto.LyricsRequest;
import com.bit_rhythm.content_service.lyrics.dto.LyricsResponse;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
import com.bit_rhythm.content_service.track.TrackService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LyricsServiceTest {

    private static final long USER = 7L;
    private static final long VIEWER = 1L;
    private static final long ARTIST_ID = 10L;
    private static final long TRACK_ID = 500L;

    @Mock TrackRepository trackRepository;
    @Mock TrackService trackService;
    @Mock ArtistService artistService;
    @Mock LyricsRepository lyricsRepository;
    @Mock CreditRepository creditRepository;

    LyricsService service;
    Artist artist = TestData.artist(ARTIST_ID, USER);

    @BeforeEach
    void setUp() {
        service = new LyricsService(trackRepository, trackService, artistService, lyricsRepository, creditRepository,
                TestData.transactionTemplate());
        when(artistService.requireOwnedBy(USER)).thenReturn(artist);
        when(trackRepository.findByIdAndIsDeleted(eq1(TRACK_ID), anyInt()))
                .thenReturn(Optional.of(TestData.draftTrack(TRACK_ID, ARTIST_ID)));
        when(lyricsRepository.findByTrackId(TRACK_ID)).thenReturn(Optional.empty());
        when(lyricsRepository.saveAndFlush(any(TrackLyrics.class))).thenAnswer(i -> i.getArgument(0));
        when(creditRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));
        when(creditRepository.findByTrackIdOrderByIdAsc(TRACK_ID)).thenReturn(List.of());
    }

    private static Long eq1(long v) {
        return org.mockito.ArgumentMatchers.eq(v);
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private static LyricsRequest request(String plain, String lrc, List<CreditDto> credits) {
        return new LyricsRequest(plain, lrc, credits);
    }

    private void assertInvalid(LyricsRequest request) {
        assertCode(ContentErrorCode.INVALID_LYRICS, () -> service.save(USER, TRACK_ID, request));
        verify(lyricsRepository, never()).saveAndFlush(any());
        verify(creditRepository, never()).deleteAllOfTrack(anyLong());
    }

    // ------------------------------------------------------------------ get

    @Test
    void getUsesTheVisibilityRuleOfTheTrack() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenThrow(new ContentException(ContentErrorCode.TRACK_NOT_FOUND));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.get(TRACK_ID, VIEWER));
        verifyNoInteractions(lyricsRepository, creditRepository);
    }

    @Test
    void getReturnsLyricsAndCredits() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        TrackLyrics lyrics = new TrackLyrics(TRACK_ID);
        lyrics.update("la la", "[00:01.00] la la");
        when(lyricsRepository.findByTrackId(TRACK_ID)).thenReturn(Optional.of(lyrics));
        when(creditRepository.findByTrackIdOrderByIdAsc(TRACK_ID)).thenReturn(List.of(new TrackCredit(TRACK_ID, "Writer", "Ann")));

        LyricsResponse response = service.get(TRACK_ID, VIEWER);

        assertEquals(TRACK_ID, response.trackId());
        assertEquals("la la", response.plainText());
        assertEquals("[00:01.00] la la", response.syncedLrc());
        assertEquals(List.of(new CreditDto("Writer", "Ann")), response.credits());
    }

    @Test
    void aTrackWithoutLyricsAndCreditsGivesAnEmptyResponseNot404() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(TestData.publishedTrack(TRACK_ID, ARTIST_ID));

        LyricsResponse response = service.get(TRACK_ID, VIEWER);

        assertNull(response.trackId());
        assertNull(response.plainText());
        assertNull(response.syncedLrc());
        assertNull(response.credits());
    }

    @Test
    void creditsCanExistWithoutLyricsText() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        when(creditRepository.findByTrackIdOrderByIdAsc(TRACK_ID)).thenReturn(List.of(new TrackCredit(TRACK_ID, "Producer", "Bob")));

        LyricsResponse response = service.get(TRACK_ID, VIEWER);

        assertNull(response.plainText());
        assertEquals(1, response.credits().size());
        assertEquals("Producer", response.credits().getFirst().role());
    }

    // ------------------------------------------------------------------ save: happy path

    @Test
    void saveCreatesTheLyricsRowAndReplacesTheCredits() {
        LyricsResponse response = service.save(USER, TRACK_ID,
                request("plain", "[00:01.00] a\n[00:02.50] b", List.of(new CreditDto(" Writer ", " Ann "), new CreditDto("Producer", "Bob"))));

        ArgumentCaptor<TrackLyrics> lyrics = ArgumentCaptor.forClass(TrackLyrics.class);
        verify(lyricsRepository).saveAndFlush(lyrics.capture());
        assertEquals(TRACK_ID, lyrics.getValue().getTrackId());
        assertEquals("plain", lyrics.getValue().getPlainText());
        verify(creditRepository).deleteAllOfTrack(TRACK_ID);
        assertEquals(List.of(new CreditDto("Writer", "Ann"), new CreditDto("Producer", "Bob")), response.credits());   // trimmed
    }

    @Test
    void saveUpdatesAnExistingLyricsRow() {
        TrackLyrics existing = new TrackLyrics(TRACK_ID);
        existing.update("old", null);
        when(lyricsRepository.findByTrackId(TRACK_ID)).thenReturn(Optional.of(existing));

        service.save(USER, TRACK_ID, request("new", null, null));

        assertEquals("new", existing.getPlainText());
        verify(lyricsRepository).saveAndFlush(existing);
    }

    @Test
    void saveWithNoCreditsClearsThem() {
        LyricsResponse response = service.save(USER, TRACK_ID, request("plain", null, null));

        verify(creditRepository).deleteAllOfTrack(TRACK_ID);
        assertTrue(response.credits().isEmpty());
    }

    @Test
    void saveTurnsBlankTextsIntoNull() {
        TrackLyrics existing = new TrackLyrics(TRACK_ID);
        existing.update("old", "[00:01.00] old");
        when(lyricsRepository.findByTrackId(TRACK_ID)).thenReturn(Optional.of(existing));

        service.save(USER, TRACK_ID, request("   ", "", null));

        assertNull(existing.getPlainText());
        assertNull(existing.getSyncedLrc());
    }

    @Test
    void saveAcceptsLrcIdTagsAndBothTimestampStyles() {
        String lrc = "[ar:Some Artist]\n[offset:500]\n\n[1:23] short\n[01:23.45] long\n[100:00] long song";

        assertDoesNotThrow(() -> service.save(USER, TRACK_ID, request(null, lrc, null)));
    }

    @Test
    void saveAcceptsWindowsLineEndingsInLrc() {
        assertDoesNotThrow(() -> service.save(USER, TRACK_ID, request(null, "[00:01.00] a\r\n[00:02.00] b", null)));
    }

    @Test
    void saveAcceptsLimitsExactly() {
        List<CreditDto> fifty = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            fifty.add(new CreditDto("Role" + i, "Name" + i));
        }

        assertDoesNotThrow(() -> service.save(USER, TRACK_ID, request("a".repeat(20_000), null, fifty)));
        assertDoesNotThrow(() -> service.save(USER, TRACK_ID, request(null, ("[00:01.00] " + "x".repeat(10) + "\n").repeat(1_800), null)));
        assertDoesNotThrow(() -> service.save(USER, TRACK_ID, request(null, null, List.of(new CreditDto("r".repeat(200), "n".repeat(200))))));
    }

    // ------------------------------------------------------------------ save: refusals

    @Test
    void saveNeedsAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.save(USER, TRACK_ID, request("x", null, null)));
    }

    @Test
    void saveOnATrackOfAnotherArtistIsNotFound() {
        when(trackRepository.findByIdAndIsDeleted(eq1(TRACK_ID), anyInt())).thenReturn(Optional.of(TestData.draftTrack(TRACK_ID, 99L)));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.save(USER, TRACK_ID, request("x", null, null)));
        verify(lyricsRepository, never()).saveAndFlush(any());
    }

    @Test
    void saveOnAnUnknownOrDeletedTrackIsNotFound() {
        when(trackRepository.findByIdAndIsDeleted(eq1(404L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.save(USER, 404L, request("x", null, null)));
    }

    @Test
    void plainTextOverTheLimitIsRefused() {
        assertInvalid(request("a".repeat(20_001), null, null));
    }

    @Test
    void syncedTextOverTheLimitIsRefused() {
        assertInvalid(request(null, "[00:01.00] " + "x".repeat(40_000), null));
    }

    @Test
    void aSyncedLineThatIsNotLrcIsRefused() {
        assertInvalid(request(null, "[00:01.00] fine\njust some text", null));
        assertInvalid(request(null, "00:01.00 no bracket", null));
        assertInvalid(request(null, "[1:2] bad seconds", null));
        assertInvalid(request(null, "[a:b] one-letter tag", null));
    }

    @Test
    void moreThanFiftyCreditsAreRefused() {
        List<CreditDto> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add(new CreditDto("Role", "Name" + i));
        }

        assertInvalid(request(null, null, tooMany));
    }

    @Test
    void aCreditWithoutARoleOrANameIsRefused() {
        assertInvalid(request(null, null, List.of(new CreditDto(null, "Ann"))));
        assertInvalid(request(null, null, List.of(new CreditDto("Writer", null))));
        assertInvalid(request(null, null, List.of(new CreditDto("   ", "Ann"))));
        assertInvalid(request(null, null, List.of(new CreditDto("Writer", ""))));
    }

    @Test
    void aCreditFieldOverTwoHundredCharactersIsRefused() {
        assertInvalid(request(null, null, List.of(new CreditDto("r".repeat(201), "Ann"))));
        assertInvalid(request(null, null, List.of(new CreditDto("Writer", "n".repeat(201)))));
    }

    // ------------------------------------------------------------------ save: race

    @Test
    void ifTheFirstInsertRacesTheWriteIsRunAgainAsAnUpdate() {
        TrackLyrics winner = new TrackLyrics(TRACK_ID);
        when(lyricsRepository.findByTrackId(TRACK_ID)).thenReturn(Optional.empty(), Optional.of(winner));
        when(lyricsRepository.saveAndFlush(any(TrackLyrics.class)))
                .thenThrow(new DataIntegrityViolationException("pk track_id"))
                .thenAnswer(i -> i.getArgument(0));

        LyricsResponse response = service.save(USER, TRACK_ID, request("mine", null, null));

        assertEquals("mine", winner.getPlainText());   // the retry updated the row the other request created
        assertEquals("mine", response.plainText());
        verify(lyricsRepository, times(2)).saveAndFlush(any(TrackLyrics.class));
    }

    @Test
    void aSecondRaceIsNotHidden() {
        when(lyricsRepository.saveAndFlush(any(TrackLyrics.class))).thenThrow(new DataIntegrityViolationException("pk"));

        assertThrows(DataIntegrityViolationException.class, () -> service.save(USER, TRACK_ID, request("x", null, null)));
    }
}

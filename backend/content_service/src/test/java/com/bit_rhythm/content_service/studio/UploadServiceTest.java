package com.bit_rhythm.content_service.studio;

import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistService;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.storage.StoredObject;
import com.bit_rhythm.content_service.studio.dto.UploadUrlRequest;
import com.bit_rhythm.content_service.studio.dto.UploadUrlResponse;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.AudioStatus;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackRepository;
import com.bit_rhythm.content_service.track.TrackService;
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

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UploadServiceTest {

    private static final long USER = 7L;
    private static final long ARTIST_ID = 10L;
    private static final long TRACK_ID = 500L;
    private static final String PUT_URL = "http://localhost:9000/signed-put";

    @Mock ArtistService artistService;
    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock TrackService trackService;
    @Mock StorageClient storageClient;
    @Mock AudioMetadataReader audioMetadataReader;

    UploadService service;
    Artist artist = TestData.artist(ARTIST_ID, USER);

    @BeforeEach
    void setUp() {
        StudioOwnership ownership = new StudioOwnership(artistService, trackRepository, albumRepository);
        service = new UploadService(ownership, trackRepository, trackService, storageClient, audioMetadataReader, TestData.properties());
        when(artistService.requireOwnedBy(USER)).thenReturn(artist);
        when(storageClient.presignUpload(anyString(), anyString(), anyString(), any(Duration.class))).thenReturn(PUT_URL);
        when(trackService.toResponses(anyList(), any())).thenReturn(List.of(mock(TrackResponse.class)));
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private Track stubDraft() {
        Track track = TestData.draftTrack(TRACK_ID, ARTIST_ID);
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(track));
        return track;
    }

    /** A track whose upload URL was issued: key set, audio PENDING_UPLOAD. */
    private Track stubPendingTrack(String key) {
        Track track = stubDraft();
        track.setAudioKey(key);
        return track;
    }

    private static UploadUrlRequest audio(String type, long size) {
        return new UploadUrlRequest(type, size);
    }

    // ------------------------------------------------------------------ createAudioUploadUrl

    @Test
    void anAudioUploadNeedsAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000)));
        verifyNoInteractions(storageClient);
    }

    @Test
    void aTrackOfAnotherArtistIsNotFoundForUploads() {
        Track other = TestData.draftTrack(TRACK_ID, 999L);
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(other));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000)));
        verify(trackRepository, never()).save(any());
        verifyNoInteractions(storageClient);
    }

    @Test
    void anUnknownTrackIsNotFoundForUploads() {
        when(trackRepository.findById(404L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.createAudioUploadUrl(USER, 404L, audio("audio/mpeg", 1000)));
    }

    @Test
    void audioUploadRefusesATypeThatIsNotAllowed() {
        stubDraft();

        for (String type : new String[]{"audio/ogg", "video/mp4", "image/png", "application/octet-stream", "text/plain", "", "   ", null}) {
            assertCode(ContentErrorCode.AUDIO_TYPE_NOT_ALLOWED, () -> service.createAudioUploadUrl(USER, TRACK_ID, audio(type, 1000)));
        }
        verify(trackRepository, never()).save(any());
        verifyNoInteractions(storageClient);
    }

    @Test
    void audioUploadAcceptsEveryAllowedType() {
        Map<String, String> extensions = Map.of("audio/mpeg", "mp3", "audio/flac", "flac", "audio/aac", "aac",
                "audio/mp4", "m4a", "audio/x-wav", "wav");
        stubDraft();

        extensions.forEach((type, ext) -> {
            UploadUrlResponse response = service.createAudioUploadUrl(USER, TRACK_ID, audio(type, 1000));

            assertTrue(response.key().matches("audio/500/[0-9a-f-]{36}\\." + ext), response.key());
        });
    }

    @Test
    void audioUploadIgnoresCaseAndParametersOfTheContentType() {
        stubDraft();

        UploadUrlResponse response = service.createAudioUploadUrl(USER, TRACK_ID, audio("Audio/MPEG; charset=binary", 1000));

        assertTrue(response.key().endsWith(".mp3"));
        verify(storageClient).presignUpload(eq(TestData.AUDIO_BUCKET), anyString(), eq("audio/mpeg"), any(Duration.class));
    }

    @Test
    void audioUploadRefusesAFileOverTheLimit() {
        stubDraft();

        assertCode(ContentErrorCode.AUDIO_TOO_LARGE, () -> service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", TestData.MAX_AUDIO_BYTES + 1)));
        verify(trackRepository, never()).save(any());
    }

    @Test
    void audioUploadAcceptsAFileExactlyAtTheLimit() {
        stubDraft();

        assertDoesNotThrow(() -> service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", TestData.MAX_AUDIO_BYTES)));
    }

    @Test
    void theTypeIsCheckedBeforeTheSize() {
        stubDraft();

        assertCode(ContentErrorCode.AUDIO_TYPE_NOT_ALLOWED,
                () -> service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/ogg", TestData.MAX_AUDIO_BYTES + 1)));
    }

    @Test
    void audioUploadKeyIsChosenByTheServiceUnderThePrefixOfTheTrack() {
        Track track = stubDraft();

        UploadUrlResponse response = service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 3_000_000));

        assertTrue(response.key().startsWith("audio/" + TRACK_ID + "/"));
        assertEquals(response.key(), track.getAudioKey());   // stored on the track
        assertEquals(PUT_URL, response.uploadUrl());
        verify(storageClient).presignUpload(TestData.AUDIO_BUCKET, response.key(), "audio/mpeg", Duration.ofMinutes(15));
    }

    @Test
    void twoUploadRequestsGetDifferentKeys() {
        stubDraft();

        String first = service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000)).key();
        String second = service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000)).key();

        assertNotEquals(first, second);
    }

    @Test
    void theUploadUrlExpiresAfterTheUploadTtl() {
        stubDraft();

        Instant before = Instant.now();
        UploadUrlResponse response = service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000));

        assertFalse(response.expiresAt().isBefore(before.plus(Duration.ofMinutes(15))));
        assertFalse(response.expiresAt().isAfter(Instant.now().plus(Duration.ofMinutes(15))));
    }

    @Test
    void askingForAnUploadUrlResetsTheAudioOfTheTrack() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);   // READY with metadata
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(track));

        service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/flac", 1000));

        assertEquals(AudioStatus.PENDING_UPLOAD, track.getAudioStatus());
        assertNull(track.getAudioContentType());
        assertNull(track.getAudioSizeBytes());
        assertNull(track.getDurationSeconds());
        assertNull(track.getBitrateKbps());
        verify(trackRepository).save(track);
    }

    @Test
    void aSecondAudioUploadReplacesThePreviousObjectAfterTheRowIsUpdated() {
        stubPendingTrack("audio/500/old.mp3");

        service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000));

        InOrder order = inOrder(trackRepository, storageClient);
        order.verify(trackRepository).save(any(Track.class));
        order.verify(storageClient).delete(TestData.AUDIO_BUCKET, "audio/500/old.mp3");
    }

    @Test
    void theFirstUploadDeletesNothing() {
        stubDraft();

        service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000));

        verify(storageClient, never()).delete(anyString(), anyString());
    }

    @Test
    void aFailingDeleteOfThePreviousObjectDoesNotFailTheRequest() {
        stubPendingTrack("audio/500/old.mp3");
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(anyString(), anyString());

        assertDoesNotThrow(() -> service.createAudioUploadUrl(USER, TRACK_ID, audio("audio/mpeg", 1000)));
    }

    // ------------------------------------------------------------------ confirmAudio

    @Test
    void confirmNeedsAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.confirmAudio(USER, TRACK_ID));
    }

    @Test
    void confirmOnATrackOfAnotherArtistIsNotFound() {
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(TestData.draftTrack(TRACK_ID, 999L)));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.confirmAudio(USER, TRACK_ID));
        verifyNoInteractions(storageClient);
    }

    @Test
    void confirmWithoutEverAskingForAnUploadUrlIsRefused() {
        stubDraft();   // audioKey null

        assertCode(ContentErrorCode.AUDIO_NOT_UPLOADED, () -> service.confirmAudio(USER, TRACK_ID));
        verifyNoInteractions(storageClient);
    }

    @Test
    void confirmRefusesAnObjectThatWasNeverUploaded() {
        stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(TestData.AUDIO_BUCKET, "audio/500/new.mp3")).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.AUDIO_NOT_UPLOADED, () -> service.confirmAudio(USER, TRACK_ID));
        verify(storageClient, never()).delete(anyString(), anyString());   // nothing to clean
        verify(trackRepository, never()).save(any());
    }

    @Test
    void confirmReadsTheRealDurationFromTheFile() {
        Track track = stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(TestData.AUDIO_BUCKET, "audio/500/new.mp3")).thenReturn(Optional.of(new StoredObject(4_200_000L, "audio/mpeg")));
        when(audioMetadataReader.read(TestData.AUDIO_BUCKET, "audio/500/new.mp3", "mp3"))
                .thenReturn(Optional.of(new AudioMetadataReader.AudioInfo(215, 320)));

        service.confirmAudio(USER, TRACK_ID);

        assertEquals(215, track.getDurationSeconds());
        assertEquals(320, track.getBitrateKbps());
        assertEquals(4_200_000L, track.getAudioSizeBytes());
        assertEquals("audio/mpeg", track.getAudioContentType());
        assertEquals(AudioStatus.READY, track.getAudioStatus());
        assertEquals("audio/500/new.mp3", track.getAudioKey());
        verify(trackRepository).save(track);
    }

    @Test
    void confirmReturnsTheTrackAsTheArtistSeesIt() {
        stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "audio/mpeg")));
        when(audioMetadataReader.read(anyString(), anyString(), anyString())).thenReturn(Optional.of(new AudioMetadataReader.AudioInfo(10, 128)));

        assertNotNull(service.confirmAudio(USER, TRACK_ID));
        verify(trackService).toResponses(anyList(), eq(USER));
    }

    @Test
    void confirmPicksTheParserFromTheRealTypeNotTheKeyOfTheClient() {
        stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "audio/flac")));
        when(audioMetadataReader.read(anyString(), anyString(), anyString())).thenReturn(Optional.of(new AudioMetadataReader.AudioInfo(10, 900)));

        service.confirmAudio(USER, TRACK_ID);

        verify(audioMetadataReader).read(TestData.AUDIO_BUCKET, "audio/500/new.mp3", "flac");
    }

    @Test
    void confirmNormalizesTheStoredContentType() {
        Track track = stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "Audio/MPEG; x=y")));
        when(audioMetadataReader.read(anyString(), anyString(), anyString())).thenReturn(Optional.of(new AudioMetadataReader.AudioInfo(10, 128)));

        service.confirmAudio(USER, TRACK_ID);

        assertEquals("audio/mpeg", track.getAudioContentType());
    }

    @Test
    void confirmAcceptsAnObjectExactlyAtTheSizeLimit() {
        stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(TestData.MAX_AUDIO_BYTES, "audio/mpeg")));
        when(audioMetadataReader.read(anyString(), anyString(), anyString())).thenReturn(Optional.of(new AudioMetadataReader.AudioInfo(10, 128)));

        assertDoesNotThrow(() -> service.confirmAudio(USER, TRACK_ID));
    }

    @Test
    void confirmDeletesAnObjectOverTheLimitAndForgetsTheKey() {
        Track track = stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(TestData.MAX_AUDIO_BYTES + 1, "audio/mpeg")));

        assertCode(ContentErrorCode.AUDIO_TOO_LARGE, () -> service.confirmAudio(USER, TRACK_ID));

        assertNull(track.getAudioKey());
        assertEquals(AudioStatus.PENDING_UPLOAD, track.getAudioStatus());
        verify(storageClient).delete(TestData.AUDIO_BUCKET, "audio/500/new.mp3");
        verifyNoInteractions(audioMetadataReader);
    }

    @Test
    void confirmDeletesAnObjectOfAForbiddenTypeThatTheClientUploadedAnyway() {
        Track track = stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "text/html")));

        assertCode(ContentErrorCode.AUDIO_TYPE_NOT_ALLOWED, () -> service.confirmAudio(USER, TRACK_ID));

        assertNull(track.getAudioKey());
        verify(storageClient).delete(TestData.AUDIO_BUCKET, "audio/500/new.mp3");
        verifyNoInteractions(audioMetadataReader);
    }

    @Test
    void confirmTreatsAMissingContentTypeAsForbidden() {
        stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, null)));

        assertCode(ContentErrorCode.AUDIO_TYPE_NOT_ALLOWED, () -> service.confirmAudio(USER, TRACK_ID));
    }

    @Test
    void confirmDeletesAFileThatIsNotValidAudio() {
        Track track = stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "audio/mpeg")));
        when(audioMetadataReader.read(anyString(), anyString(), anyString())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.AUDIO_TYPE_NOT_ALLOWED, () -> service.confirmAudio(USER, TRACK_ID));

        assertNull(track.getAudioKey());
        assertEquals(AudioStatus.PENDING_UPLOAD, track.getAudioStatus());
        verify(storageClient).delete(TestData.AUDIO_BUCKET, "audio/500/new.mp3");
    }

    @Test
    void aStorageFailureWhileReadingTheFileIsNotReportedAsInvalidAudioAndKeepsTheFile() {
        Track track = stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "audio/mpeg")));
        when(audioMetadataReader.read(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("minio down"));

        assertThrows(IllegalStateException.class, () -> service.confirmAudio(USER, TRACK_ID));

        assertEquals("audio/500/new.mp3", track.getAudioKey());   // the upload can be confirmed again later
        verify(storageClient, never()).delete(anyString(), anyString());
    }

    @Test
    void confirmIsIdempotentWhenAlreadyReady() {
        Track ready = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        when(trackRepository.findById(TRACK_ID)).thenReturn(Optional.of(ready));

        service.confirmAudio(USER, TRACK_ID);
        service.confirmAudio(USER, TRACK_ID);

        verifyNoInteractions(storageClient, audioMetadataReader);
        verify(trackRepository, never()).save(any());
    }

    @Test
    void aFailureToDeleteARejectedObjectStillAnswersWithTheOriginalError() {
        stubPendingTrack("audio/500/new.mp3");
        when(storageClient.stat(anyString(), anyString())).thenReturn(Optional.of(new StoredObject(1000, "text/html")));
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(anyString(), anyString());

        assertCode(ContentErrorCode.AUDIO_TYPE_NOT_ALLOWED, () -> service.confirmAudio(USER, TRACK_ID));
    }

    // ------------------------------------------------------------------ createCoverUploadUrl

    private static UploadUrlRequest cover(String type, long size) {
        return new UploadUrlRequest(type, size);
    }

    @Test
    void coverUploadNeedsAnArtistProfile() {
        when(artistService.requireOwnedBy(USER)).thenThrow(new ContentException(ContentErrorCode.ARTIST_PROFILE_REQUIRED));

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.createCoverUploadUrl(USER, cover("image/png", 1000)));
        verifyNoInteractions(storageClient);
    }

    @Test
    void coverUploadIssuesAKeyInTheFolderOfTheUser() {
        UploadUrlResponse response = service.createCoverUploadUrl(USER, cover("image/jpeg", 100_000));

        assertTrue(response.key().matches("covers/7/[0-9a-f-]{36}\\.jpg"), response.key());
        assertEquals(PUT_URL, response.uploadUrl());
        verify(storageClient).presignUpload(TestData.COVER_BUCKET, response.key(), "image/jpeg", Duration.ofMinutes(5));
        verifyNoInteractions(trackRepository);   // nothing is stored: the key travels back in the create/update request
    }

    @Test
    void coverUploadAcceptsEveryAllowedImageType() {
        assertTrue(service.createCoverUploadUrl(USER, cover("image/jpeg", 1000)).key().endsWith(".jpg"));
        assertTrue(service.createCoverUploadUrl(USER, cover("image/png", 1000)).key().endsWith(".png"));
        assertTrue(service.createCoverUploadUrl(USER, cover("IMAGE/WebP; q=1", 1000)).key().endsWith(".webp"));
    }

    @Test
    void coverUploadRefusesATypeThatIsNotAnAllowedImage() {
        for (String type : new String[]{"image/gif", "image/svg+xml", "audio/mpeg", "application/pdf", "", null}) {
            assertCode(ContentErrorCode.COVER_TYPE_NOT_ALLOWED, () -> service.createCoverUploadUrl(USER, cover(type, 1000)));
        }
        verifyNoInteractions(storageClient);
    }

    @Test
    void coverUploadRefusesAnImageThatIsTooLarge() {
        assertCode(ContentErrorCode.COVER_TOO_LARGE, () -> service.createCoverUploadUrl(USER, cover("image/png", TestData.MAX_COVER_BYTES + 1)));
        verifyNoInteractions(storageClient);
    }

    @Test
    void coverUploadAcceptsAnImageExactlyAtTheLimit() {
        assertDoesNotThrow(() -> service.createCoverUploadUrl(USER, cover("image/png", TestData.MAX_COVER_BYTES)));
    }

    @Test
    void theCoverTypeIsCheckedBeforeTheSize() {
        assertCode(ContentErrorCode.COVER_TYPE_NOT_ALLOWED, () -> service.createCoverUploadUrl(USER, cover("image/gif", TestData.MAX_COVER_BYTES + 1)));
    }

    @Test
    void coverKeysOfTwoUsersNeverShareAFolder() {
        when(artistService.requireOwnedBy(8L)).thenReturn(TestData.artist(11L, 8L));

        String mine = service.createCoverUploadUrl(USER, cover("image/png", 1000)).key();
        String theirs = service.createCoverUploadUrl(8L, cover("image/png", 1000)).key();

        assertTrue(mine.startsWith("covers/7/"));
        assertTrue(theirs.startsWith("covers/8/"));
    }
}

package com.bit_rhythm.content_service.stream;

import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.stream.dto.StreamResponse;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.AudioStatus;
import com.bit_rhythm.content_service.track.Track;
import com.bit_rhythm.content_service.track.TrackService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StreamServiceTest {

    private static final long VIEWER = 1L;
    private static final long TRACK_ID = 500L;
    private static final long ARTIST_ID = 10L;
    private static final String SIGNED = "http://localhost:9000/music-streaming/audio/500/file.mp3?X-Amz-Signature=abc";

    @Mock TrackService trackService;
    @Mock StorageClient storageClient;

    StreamService service;

    @BeforeEach
    void setUp() {
        service = new StreamService(trackService, storageClient, TestData.properties());
        when(storageClient.presignDownload(anyString(), anyString(), any(Duration.class))).thenReturn(SIGNED);
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    @Test
    void aPublishedTrackWithReadyAudioGivesAShortLivedUrl() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(track);

        Instant before = Instant.now();
        StreamResponse response = service.streamUrl(TRACK_ID, VIEWER);
        Instant after = Instant.now();

        assertEquals(SIGNED, response.url());
        assertFalse(response.expiresAt().isBefore(before.plus(Duration.ofMinutes(10))));
        assertFalse(response.expiresAt().isAfter(after.plus(Duration.ofMinutes(10))));
        verify(storageClient).presignDownload(TestData.AUDIO_BUCKET, "audio/500/file.mp3", Duration.ofMinutes(10));
    }

    @Test
    void theUrlIsSignedForThePrivateAudioBucketNotTheCoverBucket() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(TestData.publishedTrack(TRACK_ID, ARTIST_ID));

        service.streamUrl(TRACK_ID, VIEWER);

        verify(storageClient, never()).presignDownload(org.mockito.ArgumentMatchers.eq(TestData.COVER_BUCKET), anyString(), any());
    }

    @Test
    void aDraftIsStreamableByItsOwnerOnly() {
        Track draft = TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.DRAFT);   // audio READY
        when(trackService.findVisible(TRACK_ID, 42L)).thenReturn(draft);                                         // owner: visible
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenThrow(new ContentException(ContentErrorCode.TRACK_NOT_FOUND));   // others

        assertEquals(SIGNED, service.streamUrl(TRACK_ID, 42L).url());
        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.streamUrl(TRACK_ID, VIEWER));
    }

    @Test
    void aHiddenTrackIsStreamableByItsOwner() {
        when(trackService.findVisible(TRACK_ID, 42L)).thenReturn(TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.HIDDEN));

        assertEquals(SIGNED, service.streamUrl(TRACK_ID, 42L).url());
    }

    @Test
    void aTakenDownTrackIsNotFoundForListeners() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenThrow(new ContentException(ContentErrorCode.TRACK_NOT_FOUND));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.streamUrl(TRACK_ID, VIEWER));
        verifyNoInteractions(storageClient);
    }

    @Test
    void aTakenDownTrackIsNeverStreamedNotEvenToItsOwner() {
        when(trackService.findVisible(TRACK_ID, 42L)).thenReturn(TestData.track(TRACK_ID, ARTIST_ID, ContentStatus.TAKEN_DOWN));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.streamUrl(TRACK_ID, 42L));
        verifyNoInteractions(storageClient);
    }

    @Test
    void aTrackWithoutReadyAudioIsNotFound() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        track.setAudioStatus(AudioStatus.PENDING_UPLOAD);
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(track);

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.streamUrl(TRACK_ID, VIEWER));
        verifyNoInteractions(storageClient);
    }

    @Test
    void aTrackWhoseAudioKeyIsMissingIsNotFoundEvenIfMarkedReady() {
        Track track = TestData.publishedTrack(TRACK_ID, ARTIST_ID);
        track.setAudioKey(null);
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(track);

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.streamUrl(TRACK_ID, VIEWER));
        verifyNoInteractions(storageClient);
    }

    @Test
    void anUnknownTrackIsNotFound() {
        when(trackService.findVisible(404L, VIEWER)).thenThrow(new ContentException(ContentErrorCode.TRACK_NOT_FOUND));

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.streamUrl(404L, VIEWER));
    }

    @Test
    void streamingDoesNotCountAPlay() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(TestData.publishedTrack(TRACK_ID, ARTIST_ID));

        service.streamUrl(TRACK_ID, VIEWER);

        // the only collaborators are TrackService (read) and StorageClient (sign): nothing that can count or write
        verify(trackService).findVisible(TRACK_ID, VIEWER);
        verifyNoMoreInteractions(trackService);
        verify(storageClient).presignDownload(anyString(), anyString(), any(Duration.class));
        verifyNoMoreInteractions(storageClient);
    }

    @Test
    void aStorageFailureIsNotHidden() {
        when(trackService.findVisible(TRACK_ID, VIEWER)).thenReturn(TestData.publishedTrack(TRACK_ID, ARTIST_ID));
        when(storageClient.presignDownload(anyString(), anyString(), any(Duration.class))).thenThrow(new IllegalStateException("minio down"));

        assertThrows(IllegalStateException.class, () -> service.streamUrl(TRACK_ID, VIEWER));
    }
}

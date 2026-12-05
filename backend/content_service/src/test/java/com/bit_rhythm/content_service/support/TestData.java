package com.bit_rhythm.content_service.support;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.config.ContentProperties;
import com.bit_rhythm.content_service.genre.Genre;
import com.bit_rhythm.content_service.playlist.Playlist;
import com.bit_rhythm.content_service.playlist.PlaylistVisibility;
import com.bit_rhythm.content_service.playlist.dto.PlaylistRequest;
import com.bit_rhythm.content_service.track.AudioStatus;
import com.bit_rhythm.content_service.track.Track;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;

/**
 * Shared fixtures for the unit tests. Values of {@link #properties()} mirror application.yml, so a test that depends on a limit
 * (page size, 100 MB, 500 tracks...) uses the same number as production.
 */
public final class TestData {

    public static final long MAX_AUDIO_BYTES = 104_857_600L;
    public static final long MAX_COVER_BYTES = 5_242_880L;
    public static final String AUDIO_BUCKET = "music-streaming";
    public static final String COVER_BUCKET = "music-assets";

    private TestData() {
    }

    /** Same defaults as application.yml (content.*). maxPlaylistsPerUser is 20, maxTracks 500, maxPageSize 50, minPlaySeconds 30. */
    public static ContentProperties properties() {
        return properties(500, 20);
    }

    public static ContentProperties properties(int maxTracks, int maxPlaylistsPerUser) {
        return new ContentProperties(
                new ContentProperties.Audio(AUDIO_BUCKET, MAX_AUDIO_BYTES,
                        List.of("audio/mpeg", "audio/flac", "audio/aac", "audio/mp4", "audio/x-wav"),
                        Duration.ofMinutes(15), Duration.ofMinutes(10)),
                new ContentProperties.Cover(COVER_BUCKET, MAX_COVER_BYTES,
                        List.of("image/jpeg", "image/png", "image/webp"), Duration.ofMinutes(5)),
                new ContentProperties.Minio("http://minio:9000", "http://localhost:9000", "key", "secret"),
                new ContentProperties.Topics("content.events", "auth.events", "user.events"),
                new ContentProperties.Kafka(5, Duration.ofSeconds(1), Duration.ofSeconds(30)),
                new ContentProperties.Pagination(50),
                new ContentProperties.Playback(30),
                new ContentProperties.Playlist(maxTracks, maxPlaylistsPerUser));
    }

    /**
     * A REAL TransactionTemplate on top of a mock transaction manager: the callback really runs, an exception thrown by it
     * propagates (after a no-op rollback), and no database is needed.
     */
    public static TransactionTemplate transactionTemplate() {
        return new TransactionTemplate(mock(PlatformTransactionManager.class));
    }

    public static Artist artist(long id, long ownerUserId) {
        Artist artist = new Artist(ownerUserId, "Artist " + id);
        artist.setId(id);
        return artist;
    }

    /** DRAFT track, audio PENDING_UPLOAD, no audio key. */
    public static Track draftTrack(long id, long artistId) {
        Track track = new Track(artistId, "Track " + id);
        track.setId(id);
        return track;
    }

    /** PUBLISHED track whose audio is READY (has a key, duration, size). */
    public static Track publishedTrack(long id, long artistId) {
        Track track = new Track(artistId, "Track " + id);
        track.setId(id);
        track.setStatus(ContentStatus.PUBLISHED);
        track.setAudioStatus(AudioStatus.READY);
        track.setAudioKey("audio/" + id + "/file.mp3");
        track.setAudioContentType("audio/mpeg");
        track.setAudioSizeBytes(3_000_000L);
        track.setDurationSeconds(180);
        track.setBitrateKbps(128);
        track.setPublishedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return track;
    }

    public static Track track(long id, long artistId, ContentStatus status) {
        Track track = publishedTrack(id, artistId);
        track.setStatus(status);
        if (status == ContentStatus.DRAFT) {
            track.setPublishedAt(null);
        }
        return track;
    }

    public static Album album(long id, long artistId, ContentStatus status) {
        Album album = new Album(artistId, "Album " + id);
        album.setId(id);
        album.setStatus(status);
        if (status == ContentStatus.PUBLISHED) {
            album.setPublishedAt(Instant.parse("2026-01-01T00:00:00Z"));
        }
        return album;
    }

    public static Genre genre(long id, String name) {
        Genre genre = new Genre(name, name.toLowerCase());
        genre.setId(id);
        return genre;
    }

    public static Playlist playlist(long id, long ownerUserId, PlaylistVisibility visibility, int trackCount) {
        Playlist playlist = new Playlist(new PlaylistRequest("Playlist " + id, "desc", visibility), ownerUserId);
        playlist.setId(id);
        playlist.setTrackCount(trackCount);
        return playlist;
    }
}

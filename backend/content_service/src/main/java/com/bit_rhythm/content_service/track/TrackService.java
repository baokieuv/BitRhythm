package com.bit_rhythm.content_service.track;

import com.bit_rhythm.content_service.album.Album;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.Artist;
import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.block.BlockRepository;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.Paging;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.config.ContentProperties;
import com.bit_rhythm.content_service.genre.Genre;
import com.bit_rhythm.content_service.genre.GenreRepository;
import com.bit_rhythm.content_service.library.TrackLikeRepository;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.track.dto.TrackResponse;
import com.bit_rhythm.core.common.CommonEnums;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The listener's view of the catalog: only PUBLISHED tracks (an owner also sees their own drafts). */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackService {

    private static final int NOT_DELETED = CommonEnums.DeletedStatus.NOT_DELETED.getCode();

    private final TrackRepository trackRepository;
    private final BlockRepository blockRepository;
    private final ArtistRepository artistRepository;
    private final AlbumRepository albumRepository;
    private final GenreRepository genreRepository;
    private final TrackLikeRepository trackLikeRepository;
    private final StorageClient storageClient;
    private final ContentProperties properties;

    /** Get a track by ID, if it's visible to the viewer. */
    public TrackResponse get(Long trackId, Long viewerId) {

        Track track = trackRepository.findByIdAndIsDeleted(trackId, NOT_DELETED).orElseThrow(
                () -> new ContentException(ContentErrorCode.TRACK_NOT_FOUND));

        // Track.artistId is artists.id, NOT a user id: ownership and blocks are decided on the artist's owner user.
        Long ownerUserId = artistRepository.findById(track.getArtistId()).map(Artist::getOwnerUserId).orElse(null);

        boolean isOwner = ownerUserId != null && ownerUserId.equals(viewerId);

        if (track.getStatus() != ContentStatus.PUBLISHED && !isOwner) {
            throw new ContentException(ContentErrorCode.TRACK_NOT_FOUND);
        }

        if (!isOwner && isBlockedBy(ownerUserId, viewerId)) {
            throw new ContentException(ContentErrorCode.TRACK_NOT_FOUND);
        }

        return build(List.of(track), viewerId, false).getFirst();   // the block was just checked: no second lookup
    }

    /** New releases, optionally of one genre (genreId null = all). Keyset pagination by id, newest first. */
    public CursorPage<TrackResponse> listNew(Long genreId, Long cursor, int size, Long viewerId) {

        int limit = clampSize(size);
        Pageable pageable = PageRequest.of(0, limit + 1);
        long start = Paging.startCursor(cursor);

        List<Track> rows = genreId == null
                ? trackRepository.findByStatusAndIdLessThanExcludingBlockedViewer(ContentStatus.PUBLISHED, start, viewerId, pageable)
                : trackRepository.findByStatusAndGenreIdAndIdLessThanExcludingBlockedViewer(ContentStatus.PUBLISHED, genreId, start, viewerId, pageable);

        return toPage(rows, limit, viewerId);
    }

    /** PUBLISHED tracks of one artist (the artist page), same pagination. artistId is artists.id. */
    public CursorPage<TrackResponse> listByArtist(Long artistId, Long cursor, int size, Long viewerId) {

        Artist artist = artistRepository.findById(artistId).orElseThrow(
                () -> new ContentException(ContentErrorCode.ARTIST_NOT_FOUND));

        if (isBlockedBy(artist.getOwnerUserId(), viewerId)) {
            throw new ContentException(ContentErrorCode.ARTIST_NOT_FOUND);
        }

        int limit = clampSize(size);
        List<Track> rows = trackRepository.findByArtistIdAndStatusAndIdLessThanOrderByIdDesc(
                artistId, ContentStatus.PUBLISHED, Paging.startCursor(cursor), PageRequest.of(0, limit + 1));

        return toPage(rows, limit, viewerId);
    }

    /** The PUBLISHED tracks of an album in track-number order. The album must be visible to the viewer (same rule as AlbumService.get). */
    public List<TrackResponse> listByAlbum(Long albumId, Long viewerId) {

        Album album = albumRepository.findByIdAndIsDeleted(albumId, NOT_DELETED).orElseThrow(
                () -> new ContentException(ContentErrorCode.ALBUM_NOT_FOUND));

        Long ownerUserId = artistRepository.findById(album.getArtistId()).map(Artist::getOwnerUserId).orElse(null);
        boolean isOwner = ownerUserId != null && ownerUserId.equals(viewerId);

        if (album.getStatus() != ContentStatus.PUBLISHED && !isOwner) {
            throw new ContentException(ContentErrorCode.ALBUM_NOT_FOUND);
        }

        if (!isOwner && isBlockedBy(ownerUserId, viewerId)) {
            throw new ContentException(ContentErrorCode.ALBUM_NOT_FOUND);
        }

        return toResponses(
                trackRepository.findByAlbumIdAndStatusOrderByTrackNumberAscIdAsc(albumId, ContentStatus.PUBLISHED),
                viewerId);
    }

    /**
     * The track entity if the viewer may see it (PUBLISHED, or the viewer owns it; and the viewer has not blocked its artist),
     * else TRACK_NOT_FOUND. The single visibility rule for everything that hangs off a track (lyrics, ...).
     */
    public Track findVisible(Long trackId, Long viewerId) {

        Track track = trackRepository.findByIdAndIsDeleted(trackId, NOT_DELETED).orElseThrow(
                () -> new ContentException(ContentErrorCode.TRACK_NOT_FOUND));

        // Track.artistId is artists.id, NOT a user id: ownership and blocks are decided on the artist's owner user.
        Long ownerUserId = artistRepository.findById(track.getArtistId()).map(Artist::getOwnerUserId).orElse(null);

        boolean isOwner = ownerUserId != null && ownerUserId.equals(viewerId);

        if (track.getStatus() != ContentStatus.PUBLISHED && !isOwner) {
            throw new ContentException(ContentErrorCode.TRACK_NOT_FOUND);
        }

        if (!isOwner && isBlockedBy(ownerUserId, viewerId)) {
            throw new ContentException(ContentErrorCode.TRACK_NOT_FOUND);
        }

        return track;
    }

    /**
     * true when the artist of the track blocked the viewer: the viewer must not see, play, like or add that track anywhere.
     * The owner of the track is never blocked from their own track; a null viewer (admin) is never blocked.
     */
    public boolean isHiddenByBlock(Track track, Long viewerId) {
        Long ownerUserId = artistRepository.findById(track.getArtistId()).map(Artist::getOwnerUserId).orElse(null);
        return isBlockedBy(ownerUserId, viewerId);
    }

    /**
     * The single place that builds a TrackResponse for every list of tracks (search, playlists, library, discovery).
     * Exactly one query each for artists, albums, genres and the viewer's likes for the whole page, never one per track.
     * Order of the input is preserved.
     */
    public List<TrackResponse> toResponses(List<Track> tracks, Long viewerId) {
        return build(tracks, viewerId, true);
    }

    /**
     * The tracks of artists who blocked the viewer are left out of every list (so a page can be shorter than asked; cursors are not
     * affected because they come from the rows read, not from the rows returned). One extra query for the whole page, and none when
     * every track belongs to the viewer or there is no viewer (admin).
     */
    private List<TrackResponse> build(List<Track> allTracks, Long viewerId, boolean hideBlocked) {

        if (allTracks == null || allTracks.isEmpty()) {
            return Collections.emptyList();
        }

        List<Track> tracks = allTracks;
        Set<Long> allArtistIds = ids(allTracks, Track::getArtistId);

        Map<Long, Artist> artists = artistRepository.findByIdIn(allArtistIds).stream()
                .collect(Collectors.toMap(Artist::getId, Function.identity(), (a, b) -> a));

        if (hideBlocked && viewerId != null) {
            Set<Long> blockers = ownersWhoBlocked(viewerId, artists.values());
            if (!blockers.isEmpty()) {
                tracks = allTracks.stream()
                        .filter(t -> {
                            Artist a = artists.get(t.getArtistId());
                            return a == null || !blockers.contains(a.getOwnerUserId());
                        })
                        .toList();
                if (tracks.isEmpty()) {
                    return Collections.emptyList();
                }
            }
        }

        Set<Long> trackIds = ids(tracks, Track::getId);
        Set<Long> albumIds = ids(tracks, Track::getAlbumId);
        Set<Long> genreIds = ids(tracks, Track::getGenreId);

        Map<Long, Album> albums = albumIds.isEmpty() ? Map.of() : albumRepository.findByIdIn(albumIds).stream()
                .collect(Collectors.toMap(Album::getId, Function.identity(), (a, b) -> a));

        Map<Long, Genre> genres = genreIds.isEmpty() ? Map.of() : genreRepository.findByIdIn(genreIds).stream()
                .collect(Collectors.toMap(Genre::getId, Function.identity(), (a, b) -> a));

        Set<Long> likedIds = trackLikeRepository.findLikedTrackIds(viewerId, trackIds);

        String coverBucket = properties.cover().bucket();

        return tracks.stream().map(track -> {
            Artist artist = artists.getOrDefault(track.getArtistId(), new Artist());
            Album album = track.getAlbumId() == null ? new Album() : albums.getOrDefault(track.getAlbumId(), new Album());
            Genre genre = track.getGenreId() == null ? new Genre() : genres.getOrDefault(track.getGenreId(), new Genre());

            // Track cover, else the album cover.
            String coverKey = track.getCoverKey() != null ? track.getCoverKey() : album.getCoverKey();
            String coverUrl = coverKey == null ? null : storageClient.publicUrl(coverBucket, coverKey);

            return TrackResponse.from(track, coverUrl, artist, album, genre, likedIds.contains(track.getId()));
        }).toList();
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** true when blockerUserId (the owner of the content) blocked viewerId. Same user or null on either side: never blocked. */
    private boolean isBlockedBy(Long blockerUserId, Long viewerId) {
        return blockerUserId != null && viewerId != null && !blockerUserId.equals(viewerId)
                && blockRepository.existsByBlockerIdAndBlockedId(blockerUserId, viewerId);
    }

    /** Owners (user ids) among these artists who blocked the viewer; the viewer's own artist page is skipped. ONE query. */
    private Set<Long> ownersWhoBlocked(Long viewerId, Collection<Artist> artists) {
        List<Long> ownerIds = artists.stream().map(Artist::getOwnerUserId)
                .filter(id -> id != null && !id.equals(viewerId)).distinct().toList();
        if (ownerIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(blockRepository.findBlockerIdsAmong(viewerId, ownerIds));
    }

    private int clampSize(int size) {
        return Paging.clampSize(size, properties.pagination().maxPageSize());
    }

    /** rows were fetched with limit + 1: the extra row only tells us there is a next page and is never returned. */
    private CursorPage<TrackResponse> toPage(List<Track> rows, int limit, Long viewerId) {
        boolean hasMore = rows.size() > limit;
        List<Track> pageRows = hasMore ? rows.subList(0, limit) : rows;
        Long nextCursor = hasMore ? pageRows.getLast().getId() : null;
        return new CursorPage<>(toResponses(pageRows, viewerId), nextCursor);
    }

    private static <T> Set<Long> ids(List<T> items, Function<T, Long> getter) {
        return items.stream().map(getter).filter(Objects::nonNull).collect(Collectors.toSet());
    }
}
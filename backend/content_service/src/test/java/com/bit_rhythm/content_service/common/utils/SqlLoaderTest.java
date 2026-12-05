package com.bit_rhythm.content_service.common.utils;

import com.bit_rhythm.content_service.common.Constant;
import org.junit.jupiter.api.Test;

import java.io.UncheckedIOException;

import static org.junit.jupiter.api.Assertions.*;

/** Uses the REAL classpath: it proves that every file named in Constant.SqlPath is where SqlLoader looks for it ("sql/" + name). */
class SqlLoaderTest {

    private final SqlLoader loader = new SqlLoader();

    // KNOWN-BUG?: the files are in src/main/resources/sql/playlist/, but Constant.SqlPath names them without the "playlist/" folder,
    // so SqlLoader looks for sql/get_track_in_playlist.sql and fails at runtime (first call of PlaylistService.tracks).
    @Test
    void thePlaylistTracksQueryCanBeLoaded() {
        String sql = loader.load(Constant.SqlPath.GET_PLAYLIST_TRACKS);

        assertTrue(sql.contains("playlist_tracks"));
        assertTrue(sql.contains(":playlistId"));
        assertTrue(sql.contains(":cursor"));
        assertTrue(sql.contains(":limit"));
        assertTrue(sql.contains(":viewerId"));
    }

    @Test
    void theUpdatePositionStatementCanBeLoaded() {
        String sql = loader.load(Constant.SqlPath.UPDATE_POSITION_SQL);

        assertTrue(sql.toUpperCase().contains("UPDATE PLAYLIST_TRACKS"));
        assertTrue(sql.contains(":position"));
        assertTrue(sql.contains(":id"));
    }

    @Test
    void aMissingFileFailsWithAnUncheckedException() {
        assertThrows(UncheckedIOException.class, () -> loader.load("does/not/exist.sql"));
    }
}

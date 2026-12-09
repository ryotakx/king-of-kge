package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.File;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LibraryMigrationTest {
    private static final String DATABASE_NAME = "migration-v1-to-v5-test.db";
    private Context context;
    private LibraryDatabase database;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(DATABASE_NAME);
    }

    @After public void tearDown() {
        if (database != null) database.close();
        context.deleteDatabase(DATABASE_NAME);
    }

    @Test public void migratesV1LibraryThroughV5AndPreservesPracticeData() {
        createVersion1Database();

        database = Room.databaseBuilder(context, LibraryDatabase.class, DATABASE_NAME)
                .addMigrations(
                        LibraryDatabase.MIGRATION_1_2,
                        LibraryDatabase.MIGRATION_2_3,
                        LibraryDatabase.MIGRATION_3_4,
                        LibraryDatabase.MIGRATION_4_5,
                        LibraryDatabase.MIGRATION_5_6,
                        LibraryDatabase.MIGRATION_6_7,
                        LibraryDatabase.MIGRATION_7_8,
                        LibraryDatabase.MIGRATION_8_9)
                .allowMainThreadQueries()
                .build();

        LibraryDao dao = database.libraryDao();
        TrackEntity track = dao.getTrack("legacy-track");
        assertNotNull(track);
        assertEquals("ヨルシカ - あぶく", track.displayName);
        assertEquals("あぶく", track.title);

        LyricsEntity lyrics = dao.getLyrics("legacy-track");
        assertNotNull(lyrics);
        assertEquals("legacy lyric", lyrics.rawText);
        assertEquals("local", lyrics.origin);
        assertEquals(0L, lyrics.sourceRevision);

        PracticeStateEntity state = dao.getPracticeState();
        assertNotNull(state);
        assertEquals("legacy-track", state.trackId);
        assertEquals(44_100L, state.positionFrames);
        assertEquals(-2.0, state.semitones, 0.0);
        assertEquals(0.85, state.speed, 0.0);
        assertEquals(1, state.loopEnabled ? 1 : 0);
        assertEquals(11_025L, state.loopStartFrame);
        assertEquals(33_075L, state.loopEndFrame);
        assertEquals(0.0, state.accompanimentMix, 0.0);
        assertEquals(false, state.vocalSolo);

        TrackPracticeEntity perTrack = dao.getTrackPractice("legacy-track");
        assertNotNull(perTrack);
        assertEquals(-2.0, perTrack.semitones, 0.0);
        assertEquals(0.85, perTrack.speed, 0.0);
        assertEquals(11_025L, perTrack.loopStartFrame);
        assertEquals(33_075L, perTrack.loopEndFrame);
        assertEquals(0.0, perTrack.accompanimentMix, 0.0);
        assertEquals(false, perTrack.vocalSolo);
        try (android.database.Cursor c = database.getOpenHelper().getReadableDatabase()
                .query("SELECT name FROM sqlite_master WHERE type='table' AND name='practice_regions'")) {
            assertEquals(0, c.getCount());
        }
        dao.insertTrack(new TrackEntity("other", "other-hash", "other", "other", null,
                "tracks/other.flac", "flac", 44100, 2, 100000, 10, 1));
        dao.putTrackPractice(new TrackPracticeEntity("other", 400, 3, 1.15,
                false, 1000, 4000, 50, 0, 0, 0.70, 100));
        assertEquals(-2.0, dao.getTrackPractice("legacy-track").semitones, 0.0);
        assertEquals(3.0, dao.getTrackPractice("other").semitones, 0.0);
        assertEquals(4000L, dao.getTrackPractice("other").loopEndFrame);
        assertEquals(0.70, dao.getTrackPractice("other").accompanimentMix, 0.0001);
        assertNull(dao.getSyncLink("new-source", "new-item"));
        assertNull(dao.getTrackDefaults("legacy-track"));
        assertNull(dao.getSyncIgnore("new-source", "new-item"));
        assertEquals(0, dao.getAttachments("legacy-track").size());
        dao.insertAttachment(new SongAttachmentEntity("legacy-track", "fixture-hash", "notes.txt", "txt", 34));
        assertEquals(34, dao.attachmentBytes("legacy-track"));

        dao.putSyncLink(new SyncLinkEntity(
                "new-source", "new-item", "legacy-track", "audio-v1",
                7, "lyrics-v1", 1234));
        dao.putTrackDefaults(new TrackDefaultsEntity(
                "legacy-track", -1, 0.9, 1235));
        dao.putSyncIgnore(new SyncIgnoreEntity(
                "another-source", "another-item", 1236));
        assertNotNull(dao.getSyncLink("new-source", "new-item"));
        assertNotNull(dao.getTrackDefaults("legacy-track"));
        assertNotNull(dao.getSyncIgnore("another-source", "another-item"));
    }

    private void createVersion1Database() {
        File path = context.getDatabasePath(DATABASE_NAME);
        File parent = path.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new AssertionError("Unable to create database directory");
        }
        SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(path, null);
        try {
            db.execSQL("PRAGMA foreign_keys=ON");
            db.execSQL("CREATE TABLE tracks (" +
                    "id TEXT NOT NULL PRIMARY KEY, " +
                    "content_sha256 TEXT NOT NULL, " +
                    "display_name TEXT NOT NULL, " +
                    "title TEXT NOT NULL, " +
                    "artist TEXT, " +
                    "relative_path TEXT NOT NULL, " +
                    "format TEXT NOT NULL, " +
                    "sample_rate INTEGER NOT NULL, " +
                    "channels INTEGER NOT NULL, " +
                    "duration_frames INTEGER NOT NULL, " +
                    "size_bytes INTEGER NOT NULL, " +
                    "imported_at INTEGER NOT NULL)");
            db.execSQL("CREATE UNIQUE INDEX index_tracks_content_sha256 " +
                    "ON tracks(content_sha256)");
            db.execSQL("CREATE TABLE lyrics (" +
                    "track_id TEXT NOT NULL PRIMARY KEY, " +
                    "format TEXT NOT NULL, " +
                    "raw_text TEXT NOT NULL, " +
                    "offset_ms INTEGER NOT NULL, " +
                    "revision INTEGER NOT NULL, " +
                    "updated_at INTEGER NOT NULL, " +
                    "FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
            db.execSQL("CREATE INDEX index_lyrics_track_id ON lyrics(track_id)");
            db.execSQL("CREATE TABLE practice_regions (" +
                    "id TEXT NOT NULL PRIMARY KEY, " +
                    "track_id TEXT NOT NULL, " +
                    "name TEXT NOT NULL, " +
                    "start_frame INTEGER NOT NULL, " +
                    "end_frame INTEGER NOT NULL, " +
                    "lead_frames INTEGER NOT NULL, " +
                    "gap_ms INTEGER NOT NULL, " +
                    "rounds INTEGER NOT NULL, " +
                    "semitones REAL, " +
                    "speed REAL, " +
                    "created_at INTEGER NOT NULL, " +
                    "updated_at INTEGER NOT NULL, " +
                    "FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
            db.execSQL("CREATE INDEX index_practice_regions_track_id " +
                    "ON practice_regions(track_id)");
            db.execSQL("CREATE TABLE practice_state (" +
                    "id INTEGER NOT NULL PRIMARY KEY, " +
                    "track_id TEXT NOT NULL, " +
                    "region_id TEXT, " +
                    "position_frames INTEGER NOT NULL, " +
                    "semitones REAL NOT NULL, " +
                    "speed REAL NOT NULL, " +
                    "loop_enabled INTEGER NOT NULL, " +
                    "loop_start_frame INTEGER NOT NULL, " +
                    "loop_end_frame INTEGER NOT NULL, " +
                    "lead_frames INTEGER NOT NULL, " +
                    "gap_ms INTEGER NOT NULL, " +
                    "rounds INTEGER NOT NULL, " +
                    "updated_at INTEGER NOT NULL, " +
                    "FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
            db.execSQL("CREATE INDEX index_practice_state_track_id " +
                    "ON practice_state(track_id)");

            db.execSQL("INSERT INTO tracks VALUES (" +
                    "'legacy-track', '" + "00".repeat(32) + "', " +
                    "'ヨルシカ - あぶく', 'あぶく', 'ヨルシカ', " +
                    "'track.flac', 'flac', 44100, 2, 10346444, 29627140, 1000)");
            db.execSQL("INSERT INTO lyrics VALUES (" +
                    "'legacy-track', 'text', 'legacy lyric', 100, 3, 1001)");
            db.execSQL("INSERT INTO practice_regions VALUES (" +
                    "'legacy-region', 'legacy-track', '片段 1', " +
                    "11025, 33075, 0, 0, 0, -2.0, 0.85, 1002, 1002)");
            db.execSQL("INSERT INTO practice_state VALUES (" +
                    "1, 'legacy-track', 'legacy-region', 44100, -2.0, 0.85, " +
                    "1, 11025, 33075, 0, 0, 0, 1003)");
            db.setVersion(1);
        } finally {
            db.close();
        }
    }
}

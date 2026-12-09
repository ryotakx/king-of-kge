package dev.kareoke.prototype;

import android.content.Context;
import androidx.room.Database;
import androidx.room.migration.Migration;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(
        entities = {
                TrackEntity.class,
                LyricsEntity.class,
                PracticeStateEntity.class,
                SyncLinkEntity.class,
                TrackDefaultsEntity.class,
                SyncIgnoreEntity.class,
                TrackPracticeEntity.class,
                SongAttachmentEntity.class
        },
        version = 9,
        exportSchema = true
)
public abstract class LibraryDatabase extends RoomDatabase {
    private static volatile LibraryDatabase instance;

    public abstract LibraryDao libraryDao();

    public static LibraryDatabase get(Context context) {
        if (instance == null) {
            synchronized (LibraryDatabase.class) {
                if (instance == null) {
                    instance = Room.databaseBuilder(
                                    context.getApplicationContext(),
                                    LibraryDatabase.class,
                                    "kareoke-library.db")
                            .addMigrations(MIGRATION_1_2)
                            .addMigrations(MIGRATION_2_3)
                            .addMigrations(MIGRATION_3_4)
                            .addMigrations(MIGRATION_4_5)
                            .addMigrations(MIGRATION_5_6)
                            .addMigrations(MIGRATION_6_7)
                            .addMigrations(MIGRATION_7_8)
                            .addMigrations(MIGRATION_8_9)
                            .build();
                }
            }
        }
        return instance;
    }

    static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override public void migrate(SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE lyrics ADD COLUMN origin TEXT " +
                    "NOT NULL DEFAULT 'local'");
            database.execSQL("ALTER TABLE lyrics ADD COLUMN source_revision INTEGER " +
                    "NOT NULL DEFAULT 0");
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_links (" +
                    "source_instance_id TEXT NOT NULL, " +
                    "source_id TEXT NOT NULL, " +
                    "track_id TEXT NOT NULL, " +
                    "audio_revision TEXT NOT NULL, " +
                    "lyrics_revision INTEGER NOT NULL DEFAULT 0, " +
                    "lyrics_sha256 TEXT, " +
                    "updated_at INTEGER NOT NULL, " +
                    "PRIMARY KEY(source_instance_id, source_id), " +
                    "FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
            database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "index_sync_links_track_id ON sync_links(track_id)");
        }
    };

    static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override public void migrate(SupportSQLiteDatabase database) {
            database.execSQL("DROP INDEX IF EXISTS index_sync_links_track_id");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_sync_links_track_id " +
                    "ON sync_links(track_id)");
        }
    };

    static final Migration MIGRATION_3_4 = new Migration(3, 4) {
        @Override public void migrate(SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS track_defaults (" +
                    "track_id TEXT NOT NULL PRIMARY KEY, " +
                    "semitones REAL NOT NULL, " +
                    "speed REAL NOT NULL, " +
                    "updated_at INTEGER NOT NULL, " +
                    "FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
        }
    };

    static final Migration MIGRATION_4_5 = new Migration(4, 5) {
        @Override public void migrate(SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS sync_ignores (" +
                    "source_instance_id TEXT NOT NULL, " +
                    "source_id TEXT NOT NULL, " +
                    "ignored_at INTEGER NOT NULL, " +
                    "PRIMARY KEY(source_instance_id, source_id))");
        }
    };
    static final Migration MIGRATION_5_6 = new Migration(5, 6) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS track_practice (track_id TEXT NOT NULL PRIMARY KEY, position_frames INTEGER NOT NULL, semitones REAL NOT NULL, speed REAL NOT NULL, loop_enabled INTEGER NOT NULL, loop_start_frame INTEGER NOT NULL, loop_end_frame INTEGER NOT NULL, lead_frames INTEGER NOT NULL, gap_ms INTEGER NOT NULL, rounds INTEGER NOT NULL, updated_at INTEGER NOT NULL, FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
            db.execSQL("INSERT INTO track_practice SELECT track_id, 0, semitones, speed, 0, 0, 0, 0, 0, 0, updated_at FROM track_defaults");
            db.execSQL("INSERT OR REPLACE INTO track_practice SELECT track_id, position_frames, semitones, speed, loop_enabled, loop_start_frame, loop_end_frame, lead_frames, gap_ms, rounds, updated_at FROM practice_state");
        }
    };

    static final Migration MIGRATION_6_7 = new Migration(6, 7) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            db.execSQL("ALTER TABLE practice_state ADD COLUMN accompaniment_mix REAL NOT NULL DEFAULT 0.0");
            db.execSQL("ALTER TABLE track_practice ADD COLUMN accompaniment_mix REAL NOT NULL DEFAULT 0.0");
        }
    };

    static final Migration MIGRATION_7_8 = new Migration(7, 8) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE song_attachments (track_id TEXT NOT NULL, sha256 TEXT NOT NULL, " +
                    "name TEXT NOT NULL, format TEXT NOT NULL, bytes INTEGER NOT NULL, " +
                    "PRIMARY KEY(track_id, sha256), FOREIGN KEY(track_id) REFERENCES tracks(id) ON DELETE CASCADE)");
            db.execSQL("CREATE INDEX index_song_attachments_sha256 ON song_attachments(sha256)");
        }
    };

    static final Migration MIGRATION_8_9 = new Migration(8, 9) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            db.execSQL("DROP TABLE IF EXISTS practice_regions");
            db.execSQL("CREATE TABLE IF NOT EXISTS practice_state_v9 (" +
                    "id INTEGER NOT NULL PRIMARY KEY, " +
                    "track_id TEXT NOT NULL, " +
                    "position_frames INTEGER NOT NULL, " +
                    "semitones REAL NOT NULL, " +
                    "speed REAL NOT NULL, " +
                    "loop_enabled INTEGER NOT NULL, " +
                    "loop_start_frame INTEGER NOT NULL, " +
                    "loop_end_frame INTEGER NOT NULL, " +
                    "lead_frames INTEGER NOT NULL, " +
                    "gap_ms INTEGER NOT NULL, " +
                    "rounds INTEGER NOT NULL, " +
                    "accompaniment_mix REAL NOT NULL, " +
                    "vocal_solo INTEGER NOT NULL DEFAULT 0, " +
                    "updated_at INTEGER NOT NULL, " +
                    "FOREIGN KEY(track_id) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE)");
            db.execSQL("INSERT INTO practice_state_v9 (" +
                    "id, track_id, position_frames, semitones, speed, loop_enabled, " +
                    "loop_start_frame, loop_end_frame, lead_frames, gap_ms, rounds, " +
                    "accompaniment_mix, vocal_solo, updated_at) " +
                    "SELECT id, track_id, position_frames, semitones, speed, loop_enabled, " +
                    "loop_start_frame, loop_end_frame, lead_frames, gap_ms, rounds, " +
                    "accompaniment_mix, 0, updated_at FROM practice_state");
            db.execSQL("DROP TABLE practice_state");
            db.execSQL("ALTER TABLE practice_state_v9 RENAME TO practice_state");
            db.execSQL("CREATE INDEX IF NOT EXISTS index_practice_state_track_id ON practice_state(track_id)");
            db.execSQL("ALTER TABLE track_practice ADD COLUMN vocal_solo INTEGER NOT NULL DEFAULT 0");
        }
    };

}

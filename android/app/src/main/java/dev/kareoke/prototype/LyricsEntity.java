package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(
        tableName = "lyrics",
        foreignKeys = @ForeignKey(
                entity = TrackEntity.class,
                parentColumns = "id",
                childColumns = "track_id",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("track_id")}
)
public final class LyricsEntity {
    @PrimaryKey
    @ColumnInfo(name = "track_id") @NonNull public String trackId;
    @ColumnInfo(name = "format") @NonNull public String format;
    @ColumnInfo(name = "raw_text") @NonNull public String rawText;
    @ColumnInfo(name = "offset_ms") public long offsetMs;
    @ColumnInfo(name = "revision") public long revision;
    @ColumnInfo(name = "origin") @NonNull public String origin;
    @ColumnInfo(name = "source_revision") public long sourceRevision;
    @ColumnInfo(name = "updated_at") public long updatedAt;

    public LyricsEntity(@NonNull String trackId, @NonNull String format,
                        @NonNull String rawText, long offsetMs, long revision,
                        @NonNull String origin, long sourceRevision, long updatedAt) {
        this.trackId = trackId;
        this.format = format;
        this.rawText = rawText;
        this.offsetMs = offsetMs;
        this.revision = revision;
        this.origin = origin;
        this.sourceRevision = sourceRevision;
        this.updatedAt = updatedAt;
    }
}

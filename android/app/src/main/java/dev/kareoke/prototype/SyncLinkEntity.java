package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

@Entity(
        tableName = "sync_links",
        primaryKeys = {"source_instance_id", "source_id"},
        foreignKeys = @ForeignKey(
                entity = TrackEntity.class,
                parentColumns = "id",
                childColumns = "track_id",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("track_id")}
)
public final class SyncLinkEntity {
    @ColumnInfo(name = "source_instance_id") @NonNull public String sourceInstanceId;
    @ColumnInfo(name = "source_id") @NonNull public String sourceId;
    @ColumnInfo(name = "track_id") @NonNull public String trackId;
    @ColumnInfo(name = "audio_revision") @NonNull public String audioRevision;
    @ColumnInfo(name = "lyrics_revision") public long lyricsRevision;
    @ColumnInfo(name = "lyrics_sha256") public String lyricsSha256;
    @ColumnInfo(name = "updated_at") public long updatedAt;

    public SyncLinkEntity(@NonNull String sourceInstanceId, @NonNull String sourceId,
                          @NonNull String trackId, @NonNull String audioRevision,
                          long lyricsRevision, String lyricsSha256, long updatedAt) {
        this.sourceInstanceId = sourceInstanceId;
        this.sourceId = sourceId;
        this.trackId = trackId;
        this.audioRevision = audioRevision;
        this.lyricsRevision = lyricsRevision;
        this.lyricsSha256 = lyricsSha256;
        this.updatedAt = updatedAt;
    }
}

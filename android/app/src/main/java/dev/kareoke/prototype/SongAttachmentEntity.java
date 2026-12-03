package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

@Entity(tableName = "song_attachments", primaryKeys = {"track_id", "sha256"},
        foreignKeys = @ForeignKey(entity = TrackEntity.class, parentColumns = "id",
                childColumns = "track_id", onDelete = ForeignKey.CASCADE),
        indices = @Index("sha256"))
public final class SongAttachmentEntity {
    @NonNull @ColumnInfo(name = "track_id") public final String trackId;
    @NonNull public final String sha256;
    @NonNull public final String name;
    @NonNull public final String format;
    public final long bytes;

    public SongAttachmentEntity(@NonNull String trackId, @NonNull String sha256, @NonNull String name,
                                @NonNull String format, long bytes) {
        this.trackId = trackId;
        this.sha256 = sha256;
        this.name = name;
        this.format = format;
        this.bytes = bytes;
    }

    String blob() { return sha256 + "." + format; }
}

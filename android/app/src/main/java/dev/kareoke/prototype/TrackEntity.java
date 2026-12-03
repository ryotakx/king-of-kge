package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(
        tableName = "tracks",
        indices = {@Index(value = {"content_sha256"}, unique = true)}
)
public final class TrackEntity {
    @PrimaryKey @NonNull public String id;
    @ColumnInfo(name = "content_sha256") @NonNull public String contentSha256;
    @ColumnInfo(name = "display_name") @NonNull public String displayName;
    @ColumnInfo(name = "title") @NonNull public String title;
    @ColumnInfo(name = "artist") public String artist;
    @ColumnInfo(name = "relative_path") @NonNull public String relativePath;
    @ColumnInfo(name = "format") @NonNull public String format;
    @ColumnInfo(name = "sample_rate") public int sampleRate;
    @ColumnInfo(name = "channels") public int channels;
    @ColumnInfo(name = "duration_frames") public long durationFrames;
    @ColumnInfo(name = "size_bytes") public long sizeBytes;
    @ColumnInfo(name = "imported_at") public long importedAt;

    public TrackEntity(@NonNull String id, @NonNull String contentSha256,
                       @NonNull String displayName, @NonNull String title,
                       String artist, @NonNull String relativePath,
                       @NonNull String format, int sampleRate, int channels,
                       long durationFrames, long sizeBytes, long importedAt) {
        this.id = id;
        this.contentSha256 = contentSha256;
        this.displayName = displayName;
        this.title = title;
        this.artist = artist;
        this.relativePath = relativePath;
        this.format = format;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.durationFrames = durationFrames;
        this.sizeBytes = sizeBytes;
        this.importedAt = importedAt;
    }
}

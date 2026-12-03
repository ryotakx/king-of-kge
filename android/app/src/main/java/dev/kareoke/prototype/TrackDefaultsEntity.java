package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.PrimaryKey;

@Entity(
        tableName = "track_defaults",
        foreignKeys = @ForeignKey(
                entity = TrackEntity.class,
                parentColumns = "id",
                childColumns = "track_id",
                onDelete = ForeignKey.CASCADE
        )
)
public final class TrackDefaultsEntity {
    @PrimaryKey
    @ColumnInfo(name = "track_id") @NonNull public String trackId;
    public double semitones;
    public double speed;
    @ColumnInfo(name = "updated_at") public long updatedAt;

    public TrackDefaultsEntity(@NonNull String trackId, double semitones,
                               double speed, long updatedAt) {
        this.trackId = trackId;
        this.semitones = semitones;
        this.speed = speed;
        this.updatedAt = updatedAt;
    }
}

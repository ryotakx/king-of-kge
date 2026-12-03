package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(
        tableName = "practice_regions",
        foreignKeys = @ForeignKey(
                entity = TrackEntity.class,
                parentColumns = "id",
                childColumns = "track_id",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("track_id")}
)
public final class PracticeRegionEntity {
    @PrimaryKey @NonNull public String id;
    @ColumnInfo(name = "track_id") @NonNull public String trackId;
    @NonNull public String name;
    @ColumnInfo(name = "start_frame") public long startFrame;
    @ColumnInfo(name = "end_frame") public long endFrame;
    @ColumnInfo(name = "lead_frames") public long leadFrames;
    @ColumnInfo(name = "gap_ms") public long gapMs;
    public int rounds;
    public Double semitones;
    public Double speed;
    @ColumnInfo(name = "created_at") public long createdAt;
    @ColumnInfo(name = "updated_at") public long updatedAt;

    public PracticeRegionEntity(@NonNull String id, @NonNull String trackId,
                                @NonNull String name, long startFrame, long endFrame,
                                long leadFrames, long gapMs, int rounds,
                                Double semitones, Double speed, long createdAt,
                                long updatedAt) {
        this.id = id;
        this.trackId = trackId;
        this.name = name;
        this.startFrame = startFrame;
        this.endFrame = endFrame;
        this.leadFrames = leadFrames;
        this.gapMs = gapMs;
        this.rounds = rounds;
        this.semitones = semitones;
        this.speed = speed;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
}

package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Ignore;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(
        tableName = "practice_state",
        foreignKeys = @ForeignKey(
                entity = TrackEntity.class,
                parentColumns = "id",
                childColumns = "track_id",
                onDelete = ForeignKey.CASCADE
        ),
        indices = {@Index("track_id")}
)
public final class PracticeStateEntity {
    @PrimaryKey public int id;
    @ColumnInfo(name = "track_id") @NonNull public String trackId;
    @ColumnInfo(name = "position_frames") public long positionFrames;
    public double semitones;
    public double speed;
    @ColumnInfo(name = "loop_enabled") public boolean loopEnabled;
    @ColumnInfo(name = "loop_start_frame") public long loopStartFrame;
    @ColumnInfo(name = "loop_end_frame") public long loopEndFrame;
    @ColumnInfo(name = "lead_frames") public long leadFrames;
    @ColumnInfo(name = "gap_ms") public long gapMs;
    public int rounds;
    @ColumnInfo(name = "accompaniment_mix") public double accompanimentMix;
    @ColumnInfo(name = "vocal_solo") public boolean vocalSolo;
    @ColumnInfo(name = "updated_at") public long updatedAt;

    @Ignore
    public PracticeStateEntity(int id, @NonNull String trackId,
                               long positionFrames, double semitones, double speed,
                               boolean loopEnabled, long loopStartFrame,
                               long loopEndFrame, long leadFrames, long gapMs,
                               int rounds, long updatedAt) {
        this(id, trackId, positionFrames, semitones, speed, loopEnabled,
                loopStartFrame, loopEndFrame, leadFrames, gapMs, rounds, 0.0, false, updatedAt);
    }

    @Ignore
    public PracticeStateEntity(int id, @NonNull String trackId,
                               long positionFrames, double semitones, double speed,
                               boolean loopEnabled, long loopStartFrame,
                               long loopEndFrame, long leadFrames, long gapMs,
                               int rounds, double accompanimentMix, long updatedAt) {
        this(id, trackId, positionFrames, semitones, speed, loopEnabled,
                loopStartFrame, loopEndFrame, leadFrames, gapMs, rounds, accompanimentMix, false, updatedAt);
    }

    public PracticeStateEntity(int id, @NonNull String trackId,
                               long positionFrames, double semitones, double speed,
                               boolean loopEnabled, long loopStartFrame,
                               long loopEndFrame, long leadFrames, long gapMs,
                               int rounds, double accompanimentMix, boolean vocalSolo, long updatedAt) {
        this.id = id;
        this.trackId = trackId;
        this.positionFrames = positionFrames;
        this.semitones = semitones;
        this.speed = speed;
        this.loopEnabled = loopEnabled;
        this.loopStartFrame = loopStartFrame;
        this.loopEndFrame = loopEndFrame;
        this.leadFrames = leadFrames;
        this.gapMs = gapMs;
        this.rounds = rounds;
        this.accompanimentMix = accompanimentMix;
        this.vocalSolo = vocalSolo;
        this.updatedAt = updatedAt;
    }
}

package dev.kareoke.prototype;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;

@Entity(
        tableName = "sync_ignores",
        primaryKeys = {"source_instance_id", "source_id"}
)
public final class SyncIgnoreEntity {
    @ColumnInfo(name = "source_instance_id") @NonNull public String sourceInstanceId;
    @ColumnInfo(name = "source_id") @NonNull public String sourceId;
    @ColumnInfo(name = "ignored_at") public long ignoredAt;

    public SyncIgnoreEntity(@NonNull String sourceInstanceId,
                            @NonNull String sourceId, long ignoredAt) {
        this.sourceInstanceId = sourceInstanceId;
        this.sourceId = sourceId;
        this.ignoredAt = ignoredAt;
    }
}

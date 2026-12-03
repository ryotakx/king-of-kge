package dev.kareoke.prototype;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;

@Dao
public interface LibraryDao {
    @Query("SELECT * FROM tracks ORDER BY imported_at DESC")
    List<TrackEntity> getTracks();

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    TrackEntity getTrack(String trackId);

    @Query("SELECT * FROM tracks WHERE content_sha256 = :sha256 LIMIT 1")
    TrackEntity findTrackByHash(String sha256);

    @Query("SELECT * FROM tracks WHERE format = :format AND size_bytes = :sizeBytes")
    List<TrackEntity> findTracksByFormatAndSize(String format, long sizeBytes);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertTrack(TrackEntity track);

    @Query("UPDATE tracks SET display_name = :displayName, title = :title, " +
            "artist = :artist WHERE id = :trackId")
    int updateTrackMetadata(String trackId, String displayName, String title, String artist);

    @Query("SELECT * FROM practice_state WHERE id = 1 LIMIT 1")
    PracticeStateEntity getPracticeState();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putPracticeState(PracticeStateEntity state);

    @Query("SELECT * FROM track_practice WHERE track_id = :trackId LIMIT 1")
    TrackPracticeEntity getTrackPractice(String trackId);

    @Query("SELECT * FROM track_practice")
    List<TrackPracticeEntity> getAllTrackPractices();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putTrackPractice(TrackPracticeEntity state);

    @Query("SELECT * FROM lyrics WHERE track_id = :trackId LIMIT 1")
    LyricsEntity getLyrics(String trackId);

    @Query("SELECT track_id FROM lyrics")
    List<String> getTrackIdsWithLyrics();

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putLyrics(LyricsEntity lyrics);

    @Query("UPDATE lyrics SET offset_ms = :offsetMs, revision = revision + 1, " +
            "updated_at = :updatedAt WHERE track_id = :trackId")
    int updateLyricsOffset(String trackId, long offsetMs, long updatedAt);

    @Query("SELECT * FROM sync_links WHERE source_instance_id = :instanceId " +
            "AND source_id = :sourceId LIMIT 1")
    SyncLinkEntity getSyncLink(String instanceId, String sourceId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putSyncLink(SyncLinkEntity link);

    @Query("SELECT * FROM practice_regions WHERE track_id = :trackId ORDER BY updated_at DESC")
    List<PracticeRegionEntity> getRegions(String trackId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putRegion(PracticeRegionEntity region);

    @Query("DELETE FROM practice_regions WHERE id = :regionId")
    void deleteRegion(String regionId);

    @Query("SELECT * FROM sync_links WHERE track_id = :trackId LIMIT 1")
    SyncLinkEntity getSyncLinkByTrack(String trackId);

    @Query("SELECT * FROM sync_links WHERE track_id = :trackId")
    List<SyncLinkEntity> getSyncLinksByTrack(String trackId);

    @Query("DELETE FROM sync_links WHERE source_instance_id = :instanceId " +
            "AND source_id = :sourceId")
    void deleteSyncLink(String instanceId, String sourceId);

    @Query("DELETE FROM tracks WHERE id = :trackId")
    void deleteTrack(String trackId);

    @Query("SELECT * FROM track_defaults WHERE track_id = :trackId LIMIT 1")
    TrackDefaultsEntity getTrackDefaults(String trackId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putTrackDefaults(TrackDefaultsEntity defaults);

    @Query("SELECT * FROM sync_ignores WHERE source_instance_id = :instanceId " +
            "AND source_id = :sourceId LIMIT 1")
    SyncIgnoreEntity getSyncIgnore(String instanceId, String sourceId);

    @Query("SELECT source_id FROM sync_ignores WHERE source_instance_id = :instanceId ORDER BY source_id")
    List<String> getSyncIgnores(String instanceId);

    @Query("DELETE FROM sync_ignores WHERE source_instance_id = :instanceId AND source_id = :sourceId")
    void deleteSyncIgnore(String instanceId, String sourceId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void putSyncIgnore(SyncIgnoreEntity ignore);

    @Query("SELECT * FROM song_attachments WHERE track_id = :trackId ORDER BY name, sha256")
    List<SongAttachmentEntity> getAttachments(String trackId);

    @Query("SELECT * FROM song_attachments WHERE track_id = :trackId AND sha256 = :sha")
    SongAttachmentEntity getAttachment(String trackId, String sha);

    @Query("SELECT COALESCE(SUM(bytes), 0) FROM song_attachments WHERE track_id = :trackId")
    long attachmentBytes(String trackId);

    @Query("SELECT COUNT(*) FROM song_attachments WHERE sha256 = :sha")
    int attachmentReferences(String sha);

    @Insert
    void insertAttachment(SongAttachmentEntity attachment);

    @Query("DELETE FROM song_attachments WHERE track_id = :trackId AND sha256 = :sha")
    int deleteAttachment(String trackId, String sha);

}

package dev.kareoke.prototype;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import dev.kareoke.prototype.ui.practice.RomajiTextHelper;

public final class LibraryRepository {
    public interface Callback<T> {
        void onResult(T value);
        void onError(String message);
    }

    public static final class CurrentTrack {
        public final TrackEntity track;
        public final PracticeStateEntity state;

        CurrentTrack(TrackEntity track, PracticeStateEntity state) {
            this.track = track;
            this.state = state;
        }
    }

    static final class PlayableTrack {
        final File original;
        final File accompaniment;

        PlayableTrack(File original, File accompaniment) {
            this.original = original;
            this.accompaniment = accompaniment;
        }
    }

    public static final class AccompanimentOverview {
        public final int completed;
        public final int total;
        public final String activeTrackId;
        public final String activeTitle;
        public final int percent;
        public final boolean scheduled;

        AccompanimentOverview(int completed, int total, String activeTitle, int percent,
                              boolean scheduled) {
            this(completed, total, null, activeTitle, percent, scheduled);
        }

        AccompanimentOverview(int completed, int total, String activeTrackId,
                              String activeTitle, int percent, boolean scheduled) {
            this.completed = completed;
            this.total = total;
            this.activeTrackId = activeTrackId;
            this.activeTitle = activeTitle;
            this.percent = percent;
            this.scheduled = scheduled;
        }
    }

    public static final class TrackListItem {
        public final TrackEntity track;
        public final boolean hasAccompaniment;
        public final boolean hasLyrics;
        public final double semitones;
        public final double speed;
        public final boolean loopEnabled;
        public final long lastPracticedAt;
        public final int generatingPercent;
        public final boolean accompanimentFailed;

        public TrackListItem(TrackEntity track, boolean hasAccompaniment, boolean hasLyrics,
                      double semitones, double speed, boolean loopEnabled, long lastPracticedAt) {
            this(track, hasAccompaniment, hasLyrics, semitones, speed, loopEnabled, lastPracticedAt, -1, false);
        }

        public TrackListItem(TrackEntity track, boolean hasAccompaniment, boolean hasLyrics,
                      double semitones, double speed, boolean loopEnabled, long lastPracticedAt,
                      int generatingPercent, boolean accompanimentFailed) {
            this.track = track;
            this.hasAccompaniment = hasAccompaniment;
            this.hasLyrics = hasLyrics;
            this.semitones = semitones;
            this.speed = speed;
            this.loopEnabled = loopEnabled;
            this.lastPracticedAt = lastPracticedAt;
            this.generatingPercent = generatingPercent;
            this.accompanimentFailed = accompanimentFailed;
        }
    }

    public static final class StorageSummary {
        public final int trackCount;
        public final long tracksBytes;
        public final long accompanimentsBytes;
        public final long cacheBytes;

        public StorageSummary(int trackCount, long tracksBytes, long accompanimentsBytes, long cacheBytes) {
            this.trackCount = trackCount;
            this.tracksBytes = tracksBytes;
            this.accompanimentsBytes = accompanimentsBytes;
            this.cacheBytes = cacheBytes;
        }

        public long totalBytes() {
            return tracksBytes + accompanimentsBytes + cacheBytes;
        }
    }

    static final class SyncedLyricsResult {
        final boolean updated;
        final boolean conflict;
        final LyricsEntity lyrics;

        SyncedLyricsResult(boolean updated, boolean conflict, LyricsEntity lyrics) {
            this.updated = updated;
            this.conflict = conflict;
            this.lyrics = lyrics;
        }
    }

    private static final long MAX_BYTES = 100L * 1024 * 1024;
    private static final long MAX_LYRICS_BYTES = 2L * 1024 * 1024;
    private static final String PEER_DELETIONS = "device-sync-v1";
    private final Context context;
    private final LibraryDatabase database;
    private final LibraryDao dao;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean deduplicatedThisProcess;

    LibraryRepository(Context context) {
        this.context = context.getApplicationContext();
        LocaleUtil.init(this.context);
        database = LibraryDatabase.get(this.context);
        dao = database.libraryDao();
    }

    private String str(int resId, Object... args) {
        return LocaleUtil.localized(context).getString(resId, args);
    }

    void loadCurrent(Callback<CurrentTrack> callback) {
        worker.execute(() -> {
            try {
                CurrentTrack current = findCurrent();
                main.post(() -> callback.onResult(current));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void listTracks(Callback<List<TrackEntity>> callback) {
        worker.execute(() -> {
            try {
                List<TrackEntity> tracks = dao.getTracks();
                main.post(() -> callback.onResult(tracks));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    public void listTrackItems(Callback<List<TrackListItem>> callback) {
        worker.execute(() -> {
            try {
                List<TrackEntity> tracks = dao.getTracks();
                Map<String, TrackPracticeEntity> practiceByTrack = new HashMap<>();
                for (TrackPracticeEntity practice : dao.getAllTrackPractices()) {
                    practiceByTrack.put(practice.trackId, practice);
                }
                PracticeStateEntity currentState = dao.getPracticeState();
                java.util.Set<String> tracksWithLyrics = new java.util.HashSet<>(dao.getTrackIdsWithLyrics());
                AccompanimentProgress progress = AccompanimentProgress.read(context);
                java.util.Set<String> failedIds = AccompanimentModelStore.failedTrackIds(context);
                List<TrackListItem> items = new ArrayList<>(tracks.size());
                for (TrackEntity track : tracks) {
                    TrackPracticeEntity practice = practiceByTrack.get(track.id);
                    double semitones = 0;
                    double speed = 1.0;
                    boolean loopEnabled = false;
                    long lastPracticedAt = 0;
                    if (practice != null) {
                        semitones = practice.semitones;
                        speed = practice.speed;
                        loopEnabled = practice.loopEnabled;
                        lastPracticedAt = practice.updatedAt;
                    } else if (currentState != null && track.id.equals(currentState.trackId)) {
                        semitones = currentState.semitones;
                        speed = currentState.speed;
                        loopEnabled = currentState.loopEnabled;
                        lastPracticedAt = currentState.updatedAt;
                    } else {
                        TrackDefaultsEntity defaults = dao.getTrackDefaults(track.id);
                        if (defaults != null) {
                            semitones = defaults.semitones;
                            speed = defaults.speed;
                        }
                    }
                    boolean hasAccompaniment = accompanimentFile(context, track.id).isFile();
                    boolean hasLyrics = tracksWithLyrics.contains(track.id);
                    int genPct = (!hasAccompaniment && progress != null && track.id.equals(progress.trackId))
                            ? progress.percent : -1;
                    boolean failed = !hasAccompaniment && genPct < 0 && failedIds.contains(track.id);
                    items.add(new TrackListItem(track, hasAccompaniment, hasLyrics,
                            semitones, speed, loopEnabled, lastPracticedAt, genPct, failed));
                }
                main.post(() -> callback.onResult(items));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    public void loadStorageSummary(Callback<StorageSummary> callback) {
        worker.execute(() -> {
            try {
                List<TrackEntity> tracks = dao.getTracks();
                long tracksBytes = directorySize(new File(context.getFilesDir(), "tracks"));
                long accompanimentsBytes = directorySize(new File(context.getFilesDir(), "accompaniments"));
                long cacheBytes = directorySize(new File(context.getFilesDir(), "decoded-cache"));
                StorageSummary summary = new StorageSummary(tracks.size(), tracksBytes,
                        accompanimentsBytes, cacheBytes);
                main.post(() -> callback.onResult(summary));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    private static long directorySize(File dir) {
        if (dir == null || !dir.isDirectory()) return 0L;
        File[] children = dir.listFiles();
        if (children == null) return 0L;
        long total = 0L;
        for (File child : children) {
            if (child.isFile()) total += child.length();
            else if (child.isDirectory()) total += directorySize(child);
        }
        return total;
    }

    void importAudio(Uri uri, String displayName, Callback<CurrentTrack> callback) {
        worker.execute(() -> {
            try {
                CurrentTrack current = importAudioBlocking(uri, displayName);
                main.post(() -> callback.onResult(current));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void importSyncedAudio(File source, String displayName,
                           Callback<TrackEntity> callback) {
        worker.execute(() -> {
            try {
                CurrentTrack imported = importAudioBlocking(
                        Uri.fromFile(source), displayName, false);
                main.post(() -> callback.onResult(imported.track));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void importStaged(File directory, Callback<List<CurrentTrack>> callback) {
        worker.execute(() -> {
            try {
                File[] files = directory.listFiles((dir, name) ->
                        isSupportedAudioName(name));
                if (files == null || files.length == 0)
                    throw new IOException(str(R.string.err_repo_no_pending_audio));
                java.util.Arrays.sort(files, (left, right) ->
                        left.getName().compareToIgnoreCase(right.getName()));
                List<CurrentTrack> imported = new ArrayList<>();
                for (File file : files) {
                    CurrentTrack current = importAudioBlocking(
                            Uri.fromFile(file), file.getName(), true);
                    imported.add(current);
                    if (!file.delete()) file.deleteOnExit();
                }
                main.post(() -> callback.onResult(imported));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    private CurrentTrack importAudioBlocking(Uri uri, String displayName)
            throws Exception {
        return importAudioBlocking(uri, displayName, true);
    }

    private CurrentTrack importAudioBlocking(Uri uri, String displayName,
                                              boolean makeCurrent)
            throws Exception {
        return importAudioBlocking(uri, displayName, makeCurrent, null);
    }

    record PeerAudio(String key, String sha, String format, String title, String artist) {}

    private CurrentTrack importAudioBlocking(Uri uri, String displayName,
                                             boolean makeCurrent, PeerAudio peer) throws Exception {
        if (isAccompanimentName(displayName)) throw new IOException(str(R.string.err_repo_accomp_from_pc));
        File temporary = new File(context.getFilesDir(),
                "import-" + UUID.randomUUID() + ".part");
        try {
            boolean ncmName = displayName != null && displayName.toLowerCase(Locale.ROOT).endsWith(".ncm");
            String effectiveDisplayName = (peer == null && ncmName)
                    ? displayName.replaceFirst("(?i)\\.ncm$", "")
                    : displayName;
            ImportedAudio imported = copyAndValidate(uri, temporary, peer == null);
            if (AccompanimentModel.KIM.equals(AccompanimentModel.read(temporary)))
                throw new IOException(str(R.string.err_repo_kim_from_pc));
            String key = "flac".equals(imported.format) ? "flac:" + flacAudioIdentity(temporary) : imported.sha256;
            if (peer != null && (!peer.key.equals(key) || !peer.sha.equals(imported.sha256) ||
                    !peer.format.equals(imported.format))) throw new IOException(str(R.string.err_repo_peer_identity_mismatch));
            EmbeddedTags tags = readEmbeddedTags(temporary);
            TrackMetadataParser.Parsed parsed = TrackMetadataParser.resolve(tags.title, tags.artist, effectiveDisplayName);
            CurrentTrack result = database.runInTransaction(() -> {
                TrackEntity track = findPeerTrack(imported.sha256, key);
                if (track == null) {
                    TrackEntity existingRow = dao.findTrackByHash(imported.sha256);
                    File directory = new File(context.getFilesDir(), "tracks");
                    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
                        throw new IOException(str(R.string.err_repo_create_library_dir));
                    File destination = existingRow == null ? new File(directory, imported.sha256 + "." + imported.format)
                            : fileFor(existingRow);
                    if (destination.isFile()) {
                        if (!sha256(destination).equals(imported.sha256)) throw new IOException(str(R.string.err_repo_copy_verify_failed));
                    } else move(temporary, destination);
                    track = existingRow != null ? existingRow : new TrackEntity(UUID.randomUUID().toString(), imported.sha256, effectiveDisplayName,
                            peer == null || peer.title.isBlank() ? parsed.title : peer.title,
                            peer == null ? parsed.artist : peer.artist, "tracks/" + destination.getName(),
                            imported.format, imported.sampleRate, imported.channels, imported.durationFrames,
                            imported.sizeBytes, System.currentTimeMillis());
                    if (existingRow == null && dao.insertTrack(track) == -1) throw new IOException(str(R.string.err_repo_register_track_failed));
                }
                dao.deleteSyncIgnore(PEER_DELETIONS, key);
                PracticeStateEntity state = dao.getPracticeState();
                if (makeCurrent && (state == null || !track.id.equals(state.trackId))) {
                    state = freshPracticeState(track);
                    dao.putPracticeState(state);
                }
                return new CurrentTrack(track, state);
            });
            if (!accompanimentFile(context, result.track.id).isFile()) AccompanimentJobs.request(context);
            return result;
        } finally {
            if (temporary.exists() && !temporary.delete()) temporary.deleteOnExit();
        }
    }

    void selectTrack(String trackId, Callback<CurrentTrack> callback) {
        worker.execute(() -> {
            try {
                TrackEntity track = dao.getTrack(trackId);
                if (track == null) throw new IllegalStateException(str(R.string.err_repo_track_missing));
                PracticeStateEntity old = dao.getPracticeState();
                PracticeStateEntity state = old != null && trackId.equals(old.trackId)
                        ? old : freshPracticeState(track);
                state.trackId = trackId;
                state.updatedAt = System.currentTimeMillis();
                dao.putPracticeState(state);
                CurrentTrack current = new CurrentTrack(track, state);
                main.post(() -> callback.onResult(current));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void renameTrack(String trackId, String displayName, String title, String artist,
                     Callback<TrackEntity> callback) {
        worker.execute(() -> {
            try {
                int updated = dao.updateTrackMetadata(trackId, displayName, title, artist);
                if (updated != 1) throw new IllegalStateException(str(R.string.err_repo_track_missing));
                TrackEntity track = dao.getTrack(trackId);
                if (track == null) throw new IllegalStateException(str(R.string.err_repo_track_missing));
                main.post(() -> callback.onResult(track));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void deleteTrack(String trackId, Callback<CurrentTrack> callback) {
        worker.execute(() -> {
            try {
                TrackEntity deleted = dao.getTrack(trackId);
                if (deleted == null) throw new IOException(str(R.string.err_repo_track_missing));
                File deletedFile = fileFor(deleted);
                String key = sourceKeyForDeletion(deleted);
                long ignoredAt = System.currentTimeMillis();
                List<SyncLinkEntity> links = dao.getSyncLinksByTrack(trackId);
                database.runInTransaction(() -> {
                    for (SyncLinkEntity link : links) {
                        dao.putSyncIgnore(new SyncIgnoreEntity(
                                link.sourceInstanceId, link.sourceId, ignoredAt));
                    }
                    dao.deleteTrack(trackId);
                });
                if (deletedFile.isFile() && !deletedFile.delete())
                    deletedFile.deleteOnExit();
                deleteDecodedCache(deleted);
                deleteAccompaniment(deleted);
                AccompanimentModelStore.clearTrackFailed(context, deleted.id);
                RomajiStore.delete(context, deleted.id);
                List<TrackEntity> tracks = dao.getTracks();
                CurrentTrack next = null;
                for (TrackEntity candidate : tracks) {
                    if (fileFor(candidate).isFile()) {
                        PracticeStateEntity state = freshPracticeState(candidate);
                        dao.putPracticeState(state);
                        next = new CurrentTrack(candidate, state);
                        break;
                    }
                }
                CurrentTrack result = next;
                main.post(() -> callback.onResult(result));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void loadLyrics(String trackId, Callback<LyricsEntity> callback) {
        worker.execute(() -> {
            try {
                LyricsEntity lyrics = dao.getLyrics(trackId);
                main.post(() -> callback.onResult(lyrics));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void importLyrics(Uri uri, TrackEntity track, Callback<LyricsEntity> callback) {
        worker.execute(() -> {
            try {
                String text = readText(uri);
                LyricsEntity lyrics = storeLyrics(track, text);
                main.post(() -> callback.onResult(lyrics));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void adjustLyricsOffset(TrackEntity track, long deltaMs,
                            Callback<LyricsEntity> callback) {
        worker.execute(() -> {
            try {
                if (track == null) throw new IOException(str(R.string.err_repo_track_missing));
                LyricsEntity current = dao.getLyrics(track.id);
                if (current == null) throw new IOException(str(R.string.err_repo_no_lyrics));
                long offset = Math.max(-30_000,
                        Math.min(30_000, current.offsetMs + deltaMs));
                if (dao.updateLyricsOffset(track.id, offset,
                        System.currentTimeMillis()) != 1)
                    throw new IOException(str(R.string.err_repo_lyrics_update_failed));
                LyricsEntity updated = dao.getLyrics(track.id);
                main.post(() -> callback.onResult(updated));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void importStagedLyrics(File directory, Callback<Integer> callback) {
        worker.execute(() -> {
            try {
                File[] files = directory.listFiles((dir, name) ->
                        name.toLowerCase(Locale.ROOT).endsWith(".lrc"));
                if (files == null || files.length == 0)
                    throw new IOException(str(R.string.err_repo_no_pending_lrc));
                Map<String, TrackEntity> byName = new LinkedHashMap<>();
                for (TrackEntity track : dao.getTracks()) {
                    byName.put(LrcParser.normalizedMatchName(track.title), track);
                    byName.put(LrcParser.normalizedMatchName(track.displayName), track);
                }
                int imported = 0;
                for (File file : files) {
                    TrackEntity track = byName.get(LrcParser.normalizedMatchName(file.getName()));
                    if (track == null) continue;
                    storeLyrics(track, readText(Uri.fromFile(file)));
                    imported++;
                    if (!file.delete()) file.deleteOnExit();
                }
                int count = imported;
                main.post(() -> callback.onResult(count));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void deleteLyrics(String trackId, Callback<Boolean> callback) {
        worker.execute(() -> {
            try {
                if (trackId == null || trackId.isBlank()) throw new IOException(str(R.string.err_repo_track_missing));
                database.runInTransaction(() -> {
                    dao.deleteLyrics(trackId);
                    return null;
                });
                RomajiStore.delete(context, trackId);
                main.post(() -> callback.onResult(true));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void importAccompaniment(Uri uri, TrackEntity track, Callback<Boolean> callback) {
        worker.execute(() -> {
            File temporary = new File(context.getFilesDir(), "accomp-" + UUID.randomUUID() + ".part");
            try {
                if (track == null) throw new IOException(str(R.string.err_repo_track_missing));
                try (InputStream input = context.getContentResolver().openInputStream(uri);
                     FileOutputStream output = new FileOutputStream(temporary)) {
                    if (input == null) throw new IOException(str(R.string.err_repo_read_file_failed));
                    byte[] buffer = new byte[65536];
                    long total = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > 300L * 1024 * 1024)
                            throw new IOException(LocaleUtil.localized(context).getString(R.string.server_file_too_large));
                        output.write(buffer, 0, count);
                    }
                    output.getFD().sync();
                }
                importAccompanimentBlocking(track, temporary, false);
                main.post(() -> callback.onResult(true));
            } catch (Exception error) {
                postError(callback, error);
            } finally {
                if (temporary.isFile() && !temporary.delete()) temporary.deleteOnExit();
            }
        });
    }

    void loadRomajiAssets(TrackEntity track, List<LrcParser.Line> lyricLines, List<String> plainLines,
                          Callback<RomajiTextHelper.Assets> callback) {
        worker.execute(() -> {
            try {
                RomajiTextHelper.Assets assets = plainLines != null
                        ? RomajiTextHelper.loadForPlain(context, track, plainLines)
                        : RomajiTextHelper.load(context, track, lyricLines);
                main.post(() -> callback.onResult(assets));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void findSyncLink(String instanceId, String sourceId,
                      Callback<SyncLinkEntity> callback) {
        worker.execute(() -> {
            try {
                SyncLinkEntity link = dao.getSyncLink(instanceId, sourceId);
                main.post(() -> callback.onResult(link));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void putSyncLink(SyncLinkEntity link, Callback<SyncLinkEntity> callback) {
        worker.execute(() -> {
            try {
                dao.putSyncLink(link);
                main.post(() -> callback.onResult(link));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    SyncLinkEntity findSyncLinkBlocking(String instanceId, String sourceId) {
        return dao.getSyncLink(instanceId, sourceId);
    }

    void putSyncLinkBlocking(SyncLinkEntity link) {
        dao.putSyncLink(link);
    }

    TrackEntity getTrackBlocking(String trackId) {
        return dao.getTrack(trackId);
    }

    List<TrackEntity> listTracksBlocking() { return dao.getTracks(); }

    LyricsEntity getLyricsBlocking(String trackId) { return dao.getLyrics(trackId); }

    List<String> peerDeletions() { return dao.getSyncIgnores(PEER_DELETIONS); }

    boolean isPeerDeleted(String key) { return dao.getSyncIgnore(PEER_DELETIONS, key) != null; }

    String peerKey(TrackEntity track) throws Exception {
        return "flac".equals(track.format) ? "flac:" + currentFlacAudioHash(track) : currentFileHash(track);
    }

    private String sourceKeyForDeletion(TrackEntity track) {
        try { return peerKey(track); }
        catch (Exception missingOrDamaged) { return track.contentSha256; }
    }

    TrackEntity findPeerTrack(String hash, String key) throws Exception {
        TrackEntity exact = dao.findTrackByHash(hash);
        if (exact != null && fileFor(exact).isFile()) return exact;
        if (key.startsWith("flac:")) {
            for (TrackEntity candidate : dao.getTracks()) {
                if ("flac".equals(candidate.format) && fileFor(candidate).isFile() && peerKey(candidate).equals(key))
                    return candidate;
            }
        }
        return null;
    }

    void importPeerAudioBlocking(File file, PeerAudio source) throws Exception {
        // The candidate title is display metadata. It never supplies a file path.
        String name = source.title.replace('\\', '_').replace('/', '_');
        if (isAccompanimentName(name + "." + source.format)) name = source.sha;
        importAudioBlocking(Uri.fromFile(file), name + "." + source.format, false, source);
    }

    void importPeerLyricsBlocking(TrackEntity track, String text, long offsetMs) throws Exception {
        if (text.isBlank()) throw new IOException(str(R.string.err_repo_lyrics_empty));
        database.runInTransaction(() -> {
            if (dao.getTrack(track.id) == null) throw new IOException(str(R.string.err_repo_song_removed));
            LyricsEntity previous = dao.getLyrics(track.id);
            if (previous != null) {
                if (!previous.rawText.equals(text) || previous.offsetMs != offsetMs)
                    throw new IOException(str(R.string.err_repo_phone_has_lyrics));
                return null;
            }
            dao.putLyrics(new LyricsEntity(track.id, LrcParser.parse(PeerLyrics.lyricsText(text)).isEmpty() ? "text" : "lrc",
                    text, offsetMs, 1, "peer", 0, System.currentTimeMillis()));
            return null;
        });
    }

    void importPeerRomajiBlocking(TrackEntity track, File file) throws Exception {
        if (track == null || dao.getTrack(track.id) == null) throw new IOException(str(R.string.err_repo_song_removed));
        if (RomajiStore.exists(context, track.id)) return;
        byte[] bytes = Files.readAllBytes(file.toPath());
        RomajiStore.saveValidatedPeerBytes(context, track.id, bytes);
    }

    String currentTrackIdBlocking() {
        PracticeStateEntity state = dao.getPracticeState();
        return state == null ? null : state.trackId;
    }

    TrackEntity importSyncedAudioBlocking(File source, String displayName)
            throws Exception {
        return importAudioBlocking(Uri.fromFile(source), displayName, false).track;
    }

    boolean audioAlreadyPresentBlocking(File source) throws Exception {
        String hash = sha256(source);
        if (dao.findTrackByHash(hash) != null) return true;
        return "flac".equals(AudioDecoder.sniffFormat(source)) &&
                findEquivalentFlac(source) != null;
    }

    boolean isSyncIgnoredBlocking(String instanceId, String sourceId) {
        return dao.getSyncIgnore(instanceId, sourceId) != null;
    }

    void storeSyncedLyrics(TrackEntity track, String text, long sourceRevision,
                           Callback<SyncedLyricsResult> callback) {
        worker.execute(() -> {
            try {
                if (track == null) throw new IOException(str(R.string.err_repo_track_missing));
                if (text == null || text.isBlank()) throw new IOException(str(R.string.err_repo_lyrics_empty));
                LyricsEntity previous = dao.getLyrics(track.id);
                if (previous != null && "local".equals(previous.origin) &&
                        !previous.rawText.equals(text)) {
                    SyncedLyricsResult result =
                            new SyncedLyricsResult(false, true, previous);
                    main.post(() -> callback.onResult(result));
                    return;
                }
                List<LrcParser.Line> parsed = LrcParser.parse(text);
                long revision = previous == null ? 1 : previous.revision + 1;
                LyricsEntity lyrics = new LyricsEntity(
                        track.id, parsed.isEmpty() ? "text" : "lrc",
                        text, previous == null ? 0 : previous.offsetMs,
                        revision, "sync", sourceRevision,
                        System.currentTimeMillis());
                dao.putLyrics(lyrics);
                SyncedLyricsResult result =
                        new SyncedLyricsResult(true, false, lyrics);
                main.post(() -> callback.onResult(result));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    SyncedLyricsResult importPhoneLyricsBlocking(TrackEntity track, String sourceText, String text) throws Exception {
        if (track == null || text == null || text.isBlank()) throw new IOException(str(R.string.err_repo_lyrics_empty));
        LyricsEntity previous = dao.getLyrics(track.id);
        if (previous != null) {
            // Re-imported LRC can differ only in conversion formatting, and sync
            // history is not proof that the existing lyrics are safe to overwrite.
            if (previous.rawText.equals(sourceText) || previous.rawText.equals(text))
                return new SyncedLyricsResult(false, false, previous);
            return new SyncedLyricsResult(false, true, previous);
        }
        return storeSyncedLyricsBlocking(track, text, 0);
    }

    LyricsEntity storeAutoLyricsBlocking(String trackId, String text) throws IOException {
        if (trackId == null || text == null || text.isBlank()) return null;
        return database.runInTransaction(() -> {
            TrackEntity track = dao.getTrack(trackId);
            if (track == null || dao.getLyrics(trackId) != null) return null;
            List<LrcParser.Line> parsed = LrcParser.parse(text);
            LyricsEntity lyrics = new LyricsEntity(
                    track.id, parsed.isEmpty() ? "text" : "lrc",
                    text, 0, 1, "auto", 0, System.currentTimeMillis());
            dao.putLyrics(lyrics);
            return lyrics;
        });
    }

    boolean hasAnyRomajiBlocking(TrackEntity track, List<LrcParser.Line> lines) {
        if (track == null) return false;
        if (RomajiStore.exists(context, track.id)) return true;
        return dev.kareoke.prototype.ui.practice.RomajiTextHelper.load(context, track, lines).available;
    }

    public enum TrackManualFetchMode {
        NONE,
        FETCH_LYRICS,
        FETCH_ROMAJI
    }

    void resolveTrackMenuState(String trackId, Callback<TrackMenuState> callback) {
        worker.execute(() -> {
            try {
                TrackEntity track = dao.getTrack(trackId);
                LyricsEntity lyrics = track == null ? null : dao.getLyrics(track.id);
                TrackManualFetchMode mode = TrackManualFetchMode.NONE;
                if (track != null) {
                    if (lyrics == null) {
                        mode = TrackManualFetchMode.FETCH_LYRICS;
                    } else if (JapaneseDetector.isJapaneseLyrics(lyrics.rawText)) {
                        List<LrcParser.Line> lines = RomajiAligner.extractLyricLines(lyrics.rawText);
                        if (!hasAnyRomajiBlocking(track, lines)) {
                            mode = TrackManualFetchMode.FETCH_ROMAJI;
                        }
                    }
                }
                boolean hasAccompaniment = track != null && accompanimentFile(context, track.id).isFile();
                TrackMenuState result = new TrackMenuState(lyrics != null, hasAccompaniment, mode);
                main.post(() -> callback.onResult(result));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    static final class TrackMenuState {
        final boolean hasLyrics;
        final boolean hasAccompaniment;
        final TrackManualFetchMode fetchMode;

        TrackMenuState(boolean hasLyrics, boolean hasAccompaniment, TrackManualFetchMode fetchMode) {
            this.hasLyrics = hasLyrics;
            this.hasAccompaniment = hasAccompaniment;
            this.fetchMode = fetchMode;
        }
    }

    SyncedLyricsResult storeSyncedLyricsBlocking(
            TrackEntity track, String text, long sourceRevision) throws Exception {
        if (track == null) throw new IOException(str(R.string.err_repo_track_missing));
        if (text == null || text.isBlank()) throw new IOException(str(R.string.err_repo_lyrics_empty));
        LyricsEntity previous = dao.getLyrics(track.id);
        if (previous != null && "local".equals(previous.origin) &&
                !previous.rawText.equals(text)) {
            return new SyncedLyricsResult(false, true, previous);
        }
        List<LrcParser.Line> parsed = LrcParser.parse(text);
        long revision = previous == null ? 1 : previous.revision + 1;
        LyricsEntity lyrics = new LyricsEntity(
                track.id, parsed.isEmpty() ? "text" : "lrc",
                text, previous == null ? 0 : previous.offsetMs,
                revision, "sync", sourceRevision,
                System.currentTimeMillis());
        dao.putLyrics(lyrics);
        return new SyncedLyricsResult(true, false, lyrics);
    }

    void savePracticeState(TrackEntity track, long positionFrames,
                           double semitones, double speed, boolean loopEnabled,
                           long loopStart, long loopEnd, long leadFrames,
                           long gapMs, int rounds, double accompanimentMix, boolean vocalSolo) {
        if (track == null) return;
        double clampedMix = Double.isFinite(accompanimentMix)
                ? Math.max(0.0, Math.min(1.0, accompanimentMix)) : 0.0;
        PracticeStateEntity state = new PracticeStateEntity(
                1, track.id, positionFrames, semitones, speed,
                loopEnabled, loopStart, loopEnd, leadFrames, gapMs, rounds,
                clampedMix, vocalSolo, System.currentTimeMillis());
        worker.execute(() -> database.runInTransaction(() -> {
            dao.putTrackPractice(TrackPracticeEntity.from(state));
            PracticeStateEntity active = dao.getPracticeState();
            if (active != null && active.trackId.equals(track.id)) dao.putPracticeState(state);
        }));
    }

    void saveTrackDefaults(TrackEntity track, double semitones, double speed,
                           Callback<TrackDefaultsEntity> callback) {
        worker.execute(() -> {
            try {
                if (track == null) throw new IOException(str(R.string.err_repo_track_missing));
                TrackDefaultsEntity defaults = new TrackDefaultsEntity(
                        track.id, semitones, speed, System.currentTimeMillis());
                dao.putTrackDefaults(defaults);
                main.post(() -> callback.onResult(defaults));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    File fileFor(TrackEntity track) throws IOException {
        String root = context.getFilesDir().getCanonicalPath();
        File file = new File(context.getFilesDir(), track.relativePath);
        String path = file.getCanonicalPath();
        if (!path.startsWith(root + File.separator))
            throw new IOException(str(R.string.err_repo_invalid_library_path));
        return file;
    }

    public void loadAccompanimentOverview(Callback<AccompanimentOverview> callback) {
        worker.execute(() -> {
            try {
                List<TrackEntity> tracks = dao.getTracks();
                AccompanimentProgress progress = AccompanimentProgress.read(context);
                int completed = 0;
                String activeTrackId = null;
                String activeTitle = null;
                for (TrackEntity track : tracks) {
                    if (accompanimentFile(context, track.id).isFile()) completed++;
                    else if (progress != null && track.id.equals(progress.trackId)) {
                        activeTrackId = track.id;
                        activeTitle = track.title;
                    }
                }
                boolean scheduled = completed < tracks.size() && activeTitle == null &&
                        AccompanimentJobs.isScheduled(context);
                AccompanimentOverview overview = new AccompanimentOverview(completed, tracks.size(),
                        activeTrackId, activeTitle, progress == null ? 0 : progress.percent, scheduled);
                main.post(() -> callback.onResult(overview));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    void preparePlayback(TrackEntity track, Callback<PlayableTrack> callback) {
        worker.execute(() -> {
            try {
                AudioDecoder.Result audio = prepareOriginal(track);
                PlayableTrack playable = new PlayableTrack(audio.playableFile,
                        accompanimentFile(context, track.id));
                main.post(() -> callback.onResult(playable));
            } catch (Exception error) {
                postError(callback, error);
            }
        });
    }

    private AudioDecoder.Result prepareOriginal(TrackEntity track) throws IOException {
        File source = fileFor(track);
        if (!source.isFile()) throw new IOException(str(R.string.err_repo_track_file_missing));
        return AudioDecoder.prepare(source, new File(context.getFilesDir(), "decoded-cache"),
                track.contentSha256);
    }

    static File accompanimentFile(Context context, String trackId) {
        UUID fileId = UUID.nameUUIDFromBytes(trackId.getBytes(StandardCharsets.UTF_8));
        return new File(context.getFilesDir(), "accompaniments/" + fileId + ".flac");
    }

    String currentFileHash(TrackEntity track) throws Exception {
        return cachedAssetHash(fileFor(track), track.id);
    }

    String cachedAssetHash(File file, String key) throws Exception {
        String stamp = file.length() + ":" + file.lastModified();
        android.content.SharedPreferences cache = context.getSharedPreferences("source-file-hashes", Context.MODE_PRIVATE);
        if (stamp.equals(cache.getString(key + ".stamp", ""))) {
            String cached = cache.getString(key + ".hash", "");
            if (!cached.isEmpty()) return cached;
        }
        String hash = sha256(file);
        if (!stamp.equals(file.length() + ":" + file.lastModified())) throw new IOException(str(R.string.err_repo_file_changed_hash));
        cache.edit().putString(key + ".stamp", stamp).putString(key + ".hash", hash).apply();
        return hash;
    }

    String currentFlacAudioHash(TrackEntity track) throws Exception {
        if (!"flac".equals(track.format)) return "";
        File file = fileFor(track);
        String stamp = file.length() + ":" + file.lastModified();
        android.content.SharedPreferences cache = context.getSharedPreferences("source-file-hashes", Context.MODE_PRIVATE);
        if (stamp.equals(cache.getString(track.id + ".audio-stamp", ""))) {
            String cached = cache.getString(track.id + ".audio-hash", "");
            if (!cached.isEmpty()) return cached;
        }
        String hash = flacAudioIdentity(file);
        if (!stamp.equals(file.length() + ":" + file.lastModified())) throw new IOException(str(R.string.err_repo_orig_changed_hash));
        cache.edit().putString(track.id + ".audio-stamp", stamp).putString(track.id + ".audio-hash", hash).apply();
        return hash;
    }

    static File accompanimentModelFile(Context context, String trackId) {
        return new File(accompanimentFile(context, trackId).getPath() + ".model");
    }

    private static void writeAtomicUtf8(File target, String content) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException(LocaleUtil.appStr(R.string.err_repo_create_state_dir, "Unable to create state directory"));
        }
        File staging = new File(target.getPath() + ".part");
        try {
            Files.write(staging.toPath(), content.getBytes(StandardCharsets.UTF_8));
            try {
                android.system.Os.rename(staging.getPath(), target.getPath());
            } catch (android.system.ErrnoException ignored) {
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (staging.isFile() && !staging.delete()) staging.deleteOnExit();
        }
    }

    private static String readUtf8IfPresent(File file) {
        if (file == null || !file.isFile()) return "";
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            return "";
        }
    }

    private static void deleteModelMetadata(Context context, String trackId) {
        File modelFile = accompanimentModelFile(context, trackId);
        File staging = new File(modelFile.getPath() + ".part");
        if (modelFile.isFile() && !modelFile.delete()) modelFile.deleteOnExit();
        if (staging.isFile() && !staging.delete()) staging.deleteOnExit();
        context.getSharedPreferences("accompaniment-models", Context.MODE_PRIVATE).edit().remove(trackId).commit();
    }

    String accompanimentModel(TrackEntity track) {
        File file = accompanimentFile(context, track.id);
        String embedded = AccompanimentModel.read(file);
        if (!"unknown".equals(embedded)) return embedded;
        if (!file.isFile()) return "unknown";
        String stamp = file.length() + ":" + file.lastModified();
        if (stamp.equals(readUtf8IfPresent(accompanimentModelFile(context, track.id)))) {
            return "ht-demucs";
        }
        String stored = context.getSharedPreferences("accompaniment-models", Context.MODE_PRIVATE)
                .getString(track.id, "");
        return stored.equals(stamp) ? "ht-demucs" : "unknown";
    }

    File generationFile(TrackEntity track) throws IOException {
        File destination = accompanimentFile(context, track.id);
        File directory = destination.getParentFile();
        if (directory == null || (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()))
            throw new IOException(str(R.string.err_repo_create_accomp_dir));
        return new File(directory, destination.getName() + ".part");
    }

    AudioDecoder.Result prepareForGeneration(TrackEntity track) throws IOException {
        return AudioDecoder.prepare(fileFor(track), new File(context.getCacheDir(), "separation-source"),
                track.contentSha256);
    }

    boolean publishGenerated(TrackEntity track, AudioDecoder.Result original, File staging) {
        NativeEngine.validateAccompaniment(staging.getAbsolutePath(), original.sampleRate,
                original.channels, original.durationFrames);
        return database.runInTransaction(() -> {
            TrackEntity current = dao.getTrack(track.id);
            if (current == null || !current.contentSha256.equals(track.contentSha256)) return false;
            File destination = accompanimentFile(context, track.id);
            if (!destination.isFile()) {
                move(staging, destination);
                try {
                    writeAtomicUtf8(accompanimentModelFile(context, track.id),
                            destination.length() + ":" + destination.lastModified());
                } catch (IOException error) {
                    throw new java.io.UncheckedIOException(error);
                }
            }
            AccompanimentModelStore.clearTrackFailed(context, track.id);
            return true;
        });
    }

    void importComputerAccompanimentBlocking(TrackEntity track, File incoming) throws Exception {
        importAccompanimentBlocking(track, incoming, false);
    }

    void importPeerAccompanimentBlocking(TrackEntity track, File incoming) throws Exception {
        importAccompanimentBlocking(track, incoming, true);
    }

    private void importAccompanimentBlocking(TrackEntity track, File incoming, boolean fillOnly) throws Exception {
        AudioDecoder.Result original = prepareOriginal(track);
        File destination = accompanimentFile(context, track.id);
        File directory = destination.getParentFile();
        if (directory == null || (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()))
            throw new IOException(str(R.string.err_repo_create_accomp_dir));
        File staging = File.createTempFile("computer-", ".part", directory);
        try {
            try (InputStream source = new FileInputStream(incoming);
                 FileOutputStream target = new FileOutputStream(staging)) {
                byte[] buffer = new byte[65536];
                int bytes;
                while ((bytes = source.read(buffer)) != -1) target.write(buffer, 0, bytes);
                target.getFD().sync();
            }
            if (!"flac".equals(AudioDecoder.sniffFormat(staging))) throw new IOException(str(R.string.err_repo_accomp_must_be_flac));
            try {
                NativeEngine.validateAccompaniment(staging.getAbsolutePath(), original.sampleRate,
                        original.channels, original.durationFrames);
            } catch (RuntimeException invalid) {
                throw new IOException(str(R.string.err_repo_accomp_mismatch), invalid);
            }
            database.runInTransaction(() -> {
                TrackEntity current = dao.getTrack(track.id);
                if (current == null || !current.contentSha256.equals(track.contentSha256))
                    throw new IllegalStateException(str(R.string.err_repo_song_changed));
                if (fillOnly && destination.isFile()) {
                    if (sha256(staging).equals(sha256(destination))) return null;
                    throw new IOException(str(R.string.err_repo_phone_has_accomp));
                }
                if (AccompanimentModel.KIM.equals(AccompanimentModel.read(staging)) &&
                        AccompanimentModel.KIM.equals(AccompanimentModel.read(destination))) return null;
                deleteModelMetadata(context, track.id);
                try {
                    Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                    try {
                        Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException error) {
                        throw new java.io.UncheckedIOException(error);
                    }
                } catch (IOException error) {
                    throw new java.io.UncheckedIOException(error);
                }
                return null;
            });
            AccompanimentModelStore.clearTrackFailed(context, track.id);
            AccompanimentJobs.notifyReady(context, track.id);
        } finally {
            if (staging.isFile()) staging.delete();
        }
    }

    private void deleteAccompaniment(TrackEntity track) {
        deleteModelMetadata(context, track.id);
        AccompanimentModelStore.clearTrackFailed(context, track.id);
        File file = accompanimentFile(context, track.id);
        File staging = new File(file.getPath() + ".part");
        if (file.isFile() && !file.delete()) file.deleteOnExit();
        if (staging.isFile() && !staging.delete()) staging.deleteOnExit();
    }

    void close() {
        worker.shutdown();
    }

    private CurrentTrack findCurrent() throws Exception {
        deduplicateOnce();
        PracticeStateEntity state = dao.getPracticeState();
        TrackEntity track = state == null ? null : dao.getTrack(state.trackId);
        if (track != null && !fileFor(track).isFile()) track = null;
        if (track == null) {
            File legacy = new File(context.getFilesDir(), "track.flac");
            if (legacy.isFile()) track = importLegacy(legacy);
        }
        if (track == null) {
            List<TrackEntity> tracks = dao.getTracks();
            for (TrackEntity candidate : tracks) {
                if (fileFor(candidate).isFile()) {
                    track = candidate;
                    break;
                }
            }
        }
        if (track == null) return null;
        if (state == null || !track.id.equals(state.trackId)) {
            state = freshPracticeState(track);
            dao.putPracticeState(state);
        }
        return new CurrentTrack(track, state);
    }

    private LyricsEntity storeLyrics(TrackEntity track, String text) throws IOException {
        if (track == null) throw new IOException(str(R.string.err_repo_track_missing));
        if (text == null || text.isBlank()) throw new IOException(str(R.string.err_repo_lyrics_empty));
        List<LrcParser.Line> parsed = LrcParser.parse(text);
        LyricsEntity previous = dao.getLyrics(track.id);
        long revision = previous == null ? 1 : previous.revision + 1;
        LyricsEntity lyrics = new LyricsEntity(
                track.id, parsed.isEmpty() ? "text" : "lrc",
                text, 0, revision, "local", 0, System.currentTimeMillis());
        dao.putLyrics(lyrics);
        RomajiStore.delete(context, track.id);
        return lyrics;
    }

    private String readText(Uri uri) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException(str(R.string.err_repo_read_lyrics_failed));
            byte[] data = readLimited(input, MAX_LYRICS_BYTES);
            return decodeLyricsBytes(data);
        }
    }

    static String decodeLyricsBytes(byte[] data) {
        if (data.length >= 2 && (data[0] & 0xff) == 0xfe && (data[1] & 0xff) == 0xff) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16BE);
        }
        if (data.length >= 2 && (data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xfe) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16LE);
        }
        if (data.length >= 3 && (data[0] & 0xff) == 0xef && (data[1] & 0xff) == 0xbb && (data[2] & 0xff) == 0xbf) {
            return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        }
        try {
            String utf8 = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
            if (!utf8.contains("\u0000")) return utf8;
        } catch (CharacterCodingException ignored) {
        }
        if (data.length >= 2 && (data.length & 1) == 0) {
            int evenZeros = 0, oddZeros = 0;
            int limit = Math.min(data.length, 128);
            for (int i = 0; i < limit; i++) {
                if (data[i] == 0) {
                    if ((i & 1) == 0) evenZeros++;
                    else oddZeros++;
                }
            }
            if (evenZeros + oddZeros > 0) {
                return new String(data, evenZeros > oddZeros ? StandardCharsets.UTF_16BE : StandardCharsets.UTF_16LE);
            }
        }
        String strictSjis = null;
        String strictGb = null;
        try {
            strictSjis = Charset.forName("Shift_JIS").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (Exception ignored) {
        }
        try {
            strictGb = Charset.forName("GB18030").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (Exception ignored) {
        }
        if (strictSjis != null && strictGb == null) return strictSjis;
        if (strictGb != null && strictSjis == null) return strictGb;
        if (strictSjis != null) {
            int sjisKana = countKana(strictSjis);
            int gbKana = countKana(strictGb);
            if ((JapaneseDetector.isJapaneseLyrics(strictSjis) && !JapaneseDetector.isJapaneseLyrics(strictGb))
                    || (sjisKana >= 4 && sjisKana > gbKana * 2)) {
                return strictSjis;
            }
            return strictGb;
        }
        return Charset.forName("GB18030").decode(ByteBuffer.wrap(data)).toString();
    }

    private static int countKana(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (JapaneseDetector.isKana(cp)) count++;
        }
        return count;
    }

    private byte[] readLimited(InputStream input, long limit) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > limit) throw new IOException(str(R.string.err_repo_lyrics_too_large));
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private TrackEntity importLegacy(File file) throws Exception {
        String hash = sha256(file);
        TrackEntity existing = dao.findTrackByHash(hash);
        if (existing != null) return existing;
        AudioMetadata metadata = metadata(file);
        EmbeddedTags tags = readEmbeddedTags(file);
        TrackMetadataParser.Parsed parsed = TrackMetadataParser.resolve(tags.title, tags.artist, file.getName());
        TrackEntity track = new TrackEntity(
                UUID.randomUUID().toString(), hash, file.getName(), parsed.title,
                parsed.artist, file.getName(), "flac", metadata.sampleRate,
                metadata.channels, metadata.durationFrames, file.length(),
                System.currentTimeMillis());
        dao.insertTrack(track);
        TrackEntity stored = dao.findTrackByHash(hash);
        AccompanimentJobs.request(context);
        return stored == null ? track : stored;
    }

    private ImportedAudio copyAndValidate(Uri uri, File temporary, boolean allowNcm) throws Exception {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        long total = 0;
        byte[] prefix = new byte[8];
        int prefixRead = 0;
        boolean ncmContainer = false;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(temporary)) {
            if (input == null) throw new IOException(str(R.string.err_repo_read_file_failed));
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (prefixRead < 8) {
                    int take = Math.min(8 - prefixRead, count);
                    System.arraycopy(buffer, 0, prefix, prefixRead, take);
                    prefixRead += take;
                    if (prefixRead == 8 && allowNcm) {
                        ncmContainer = java.util.Arrays.equals(
                                prefix, "CTENFDAM".getBytes(StandardCharsets.US_ASCII));
                    }
                }
                total += count;
                long limit = ncmContainer ? MAX_BYTES + 16L * 1024 * 1024 : MAX_BYTES;
                if (total > limit) throw new IOException(str(R.string.err_repo_file_exceeds_100mb));
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        }
        String hash = toHex(digest.digest());
        if (allowNcm && NcmDecoder.hasMagic(temporary)) {
            File decodedTemp = new File(temporary.getParentFile(), "ncm-" + UUID.randomUUID() + ".decoded");
            try {
                NcmDecoder.decode(temporary, decodedTemp);
                Files.move(decodedTemp.toPath(), temporary.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                if (decodedTemp.exists() && !decodedTemp.delete()) decodedTemp.deleteOnExit();
            }
            hash = sha256(temporary);
            total = temporary.length();
        }
        File cache = new File(context.getFilesDir(), "decoded-cache");
        AudioDecoder.Result decoded = AudioDecoder.prepare(temporary, cache, hash);
        return new ImportedAudio(hash, total, decoded.format,
                decoded.sampleRate, decoded.channels, decoded.durationFrames);
    }

    private static AudioMetadata metadata(File file) {
        long handle = NativeEngine.open(file.getAbsolutePath());
        try {
            return new AudioMetadata(
                    NativeEngine.rate(handle),
                    NativeEngine.channels(handle),
                    NativeEngine.totalFrames(handle));
        } finally {
            NativeEngine.close(handle);
        }
    }

    private static void move(File source, File destination) throws IOException {
        try {
            Files.move(source.toPath(), destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(source.toPath(), destination.toPath());
        }
    }

    static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return toHex(digest.digest());
    }

    static String toHex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) text.append(String.format(Locale.ROOT, "%02x", value));
        return text.toString();
    }

    private static String titleFrom(String displayName) {
        if (displayName == null || displayName.isBlank()) return LocaleUtil.appStr(R.string.track_untitled, "Untitled track");
        int dot = displayName.lastIndexOf('.');
        return dot > 0 ? displayName.substring(0, dot) : displayName;
    }

    private PracticeStateEntity freshPracticeState(TrackEntity track) {
        TrackPracticeEntity saved = dao.getTrackPractice(track.id);
        if (saved != null) return saved.asCurrent();
        TrackDefaultsEntity defaults = dao.getTrackDefaults(track.id);
        double semitones = defaults == null ? 0 : defaults.semitones;
        double speed = defaults == null ? 1 : defaults.speed;
        return new PracticeStateEntity(
                1, track.id, 0, semitones, speed,
                false, 0, 0, 0, 0, 0, System.currentTimeMillis());
    }

    private TrackEntity findEquivalentFlac(File incoming) throws Exception {
        String identity = flacAudioIdentity(incoming);
        List<TrackEntity> tracks = dao.getTracks();
        for (TrackEntity candidate : tracks) {
            if (!"flac".equals(candidate.format)) continue;
            File file;
            try {
                file = fileFor(candidate);
            } catch (IOException ignored) {
                continue;
            }
            if (!file.isFile()) continue;
            if (identity.equals(flacAudioIdentity(file))) return candidate;
        }
        return null;
    }

    /**
     * Hashes the FLAC frame stream after metadata blocks. Different metadata order or
     * padding no longer creates a second track while the encoded audio remains intact.
     */
    private static String flacAudioIdentity(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] marker = new byte[4];
            if (input.read(marker) != 4 || marker[0] != 'f' || marker[1] != 'L' ||
                    marker[2] != 'a' || marker[3] != 'C')
                throw new IOException(LocaleUtil.appStr(R.string.err_repo_invalid_flac, "Invalid FLAC file"));
            byte[] header = new byte[4];
            while (true) {
                if (input.read(header) != 4)
                    throw new IOException(LocaleUtil.appStr(R.string.err_repo_flac_truncated, "FLAC metadata truncated"));
                boolean last = (header[0] & 0x80) != 0;
                int length = (header[1] & 0xff) << 16 |
                        (header[2] & 0xff) << 8 | (header[3] & 0xff);
                long skipped = 0;
                while (skipped < length) {
                    long changed = input.skip(length - skipped);
                    if (changed <= 0)
                        throw new IOException(LocaleUtil.appStr(R.string.err_repo_flac_metadata_read, "Failed to read FLAC metadata"));
                    skipped += changed;
                }
                if (last) break;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            return toHex(digest.digest());
        }
    }

    private static EmbeddedTags readEmbeddedTags(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            String artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (artist == null || artist.isBlank()) {
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
            }
            return new EmbeddedTags(title, artist);
        } catch (Exception ignored) {
            return new EmbeddedTags(null, null);
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static final class EmbeddedTags {
        final String title;
        final String artist;

        EmbeddedTags(String title, String artist) {
            this.title = title;
            this.artist = artist;
        }
    }

    private void deduplicateOnce() {
        if (deduplicatedThisProcess) return;
        deduplicatedThisProcess = true;
        try {
            List<TrackEntity> tracks = new ArrayList<>(dao.getTracks());
            Collections.reverse(tracks);
            Map<String, TrackEntity> seen = new HashMap<>();
            for (TrackEntity track : tracks) {
                try {
                    String identity = "flac".equals(track.format)
                            ? currentFlacAudioHash(track)
                            : track.contentSha256;
                    TrackEntity canonical = seen.putIfAbsent(identity, track);
                    if (canonical != null) mergeDuplicate(canonical, track);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
            // Deduplication is maintenance; a damaged malformed file must not hide
            // the rest of the library or block startup.
        }
    }

    private void mergeDuplicate(TrackEntity canonical, TrackEntity duplicate)
            throws IOException {
        if (canonical.id.equals(duplicate.id)) return;
        File duplicateFile = fileFor(duplicate);
        boolean merged = database.runInTransaction(() -> {
            PracticeStateEntity state = dao.getPracticeState();
            if (state != null && duplicate.id.equals(state.trackId)) {
                state.trackId = canonical.id;
                state.updatedAt = System.currentTimeMillis();
                dao.putPracticeState(state);
            }
            LyricsEntity canonicalLyrics = dao.getLyrics(canonical.id);
            LyricsEntity duplicateLyrics = dao.getLyrics(duplicate.id);
            if (canonicalLyrics == null && duplicateLyrics != null) {
                duplicateLyrics.trackId = canonical.id;
                dao.putLyrics(duplicateLyrics);
            }
            for (SyncLinkEntity link : dao.getSyncLinksByTrack(duplicate.id)) {
                dao.deleteSyncLink(link.sourceInstanceId, link.sourceId);
                link.trackId = canonical.id;
                dao.putSyncLink(link);
            }
            TrackDefaultsEntity defaults = dao.getTrackDefaults(duplicate.id);
            if (defaults != null && dao.getTrackDefaults(canonical.id) == null) {
                defaults.trackId = canonical.id;
                defaults.updatedAt = System.currentTimeMillis();
                dao.putTrackDefaults(defaults);
            }
            dao.deleteTrack(duplicate.id);
            return true;
        });
        if (!merged) return;
        if (!duplicateFile.equals(fileFor(canonical)) &&
                duplicateFile.isFile() && !duplicateFile.delete())
            duplicateFile.deleteOnExit();
        deleteDecodedCache(duplicate);
        deleteAccompaniment(duplicate);
    }

    private void deleteDecodedCache(TrackEntity track) {
        if ("flac".equals(track.format) || "wav".equals(track.format)) return;
        File cache = AudioDecoder.cacheFile(
                new File(context.getFilesDir(), "decoded-cache"),
                track.contentSha256);
        if (cache.isFile() && !cache.delete()) cache.deleteOnExit();
    }

    private static void postError(Callback<?> callback, Exception error) {
        String message = error.getMessage();
        String text = message == null || message.isBlank()
                ? error.getClass().getSimpleName() : message;
        new Handler(Looper.getMainLooper()).post(() -> callback.onError(text));
    }

    private static boolean isSupportedAudioName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (isAccompanimentName(name)) return false;
        return lower.endsWith(".flac") || lower.endsWith(".mp3") ||
                lower.endsWith(".m4a") || lower.endsWith(".aac") ||
                lower.endsWith(".wav") || lower.endsWith(".ncm");
    }

    static boolean isAccompanimentName(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).matches(".*\\.instrumental(?:\\.flac)?$");
    }

    private static final class AudioMetadata {
        final int sampleRate;
        final int channels;
        final long durationFrames;

        AudioMetadata(int sampleRate, int channels, long durationFrames) {
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.durationFrames = durationFrames;
        }
    }

    private static final class ImportedAudio {
        final String sha256;
        final long sizeBytes;
        final String format;
        final int sampleRate;
        final int channels;
        final long durationFrames;

        ImportedAudio(String sha256, long sizeBytes, String format,
                      int sampleRate, int channels, long durationFrames) {
            this.sha256 = sha256;
            this.sizeBytes = sizeBytes;
            this.format = format;
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.durationFrames = durationFrames;
        }
    }
}

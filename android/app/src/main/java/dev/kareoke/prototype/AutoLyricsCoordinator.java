package dev.kareoke.prototype;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Serial background coordinator for silent online lyrics/romaji enrichment on local imports
 * and explicit user-triggered track-menu lookups. Never triggered by PeerSync.
 */
public final class AutoLyricsCoordinator {
    private static final String TAG = "KareokeAutoLyrics";
    private static final long BATCH_PACING_MS = 300;
    private static volatile AutoLyricsCoordinator instance;

    public interface Listener {
        void onTrackEnriched(String trackId, boolean lyricsAdded, boolean romajiAdded);
    }

    public enum ManualOutcome {
        LYRICS_AND_ROMAJI_ADDED,
        LYRICS_ADDED,
        ROMAJI_ADDED,
        NOT_FOUND_LYRICS,
        NOT_FOUND_ROMAJI,
        NETWORK_ERROR,
        ALREADY_COMPLETE
    }

    public interface ManualCallback {
        void onComplete(ManualOutcome outcome);
    }

    private final Context context;
    private final LibraryRepository library;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kareoke-auto-lyrics");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });
    private final Set<String> queuedIds = new HashSet<>();
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();

    private AutoLyricsCoordinator(Context context) {
        this.context = context.getApplicationContext();
        this.library = new LibraryRepository(this.context);
    }

    public static AutoLyricsCoordinator get(Context context) {
        if (instance == null) {
            synchronized (AutoLyricsCoordinator.class) {
                if (instance == null) {
                    instance = new AutoLyricsCoordinator(context);
                }
            }
        }
        return instance;
    }

    public void addListener(Listener listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        if (listener != null) listeners.remove(listener);
    }

    public void enqueueAuto(List<String> trackIds) {
        if (trackIds == null || trackIds.isEmpty()) return;
        final List<String> accepted;
        synchronized (queuedIds) {
            accepted = new java.util.ArrayList<>(trackIds.size());
            for (String id : trackIds) {
                if (id != null && !id.isBlank() && queuedIds.add(id)) {
                    accepted.add(id);
                }
            }
        }
        if (accepted.isEmpty()) return;
        executor.execute(() -> {
            boolean circuitTripped = false;
            try {
                for (int i = 0; i < accepted.size(); i++) {
                    String id = accepted.get(i);
                    if (circuitTripped) continue;
                    if (i > 0) {
                        try {
                            Thread.sleep(BATCH_PACING_MS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    try {
                        EnrichOutcome res = processTrack(id);
                        if (res.networkOrRateLimitError) {
                            circuitTripped = true;
                            Log.w(TAG, "Batch circuit tripped; pausing remaining auto-fetch tasks");
                        } else if (res.lyricsAdded || res.romajiAdded) {
                            notifyEnriched(id, res.lyricsAdded, res.romajiAdded);
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Auto-fetch skipped for track=" + id);
                    }
                }
            } finally {
                synchronized (queuedIds) {
                    queuedIds.removeAll(accepted);
                }
            }
        });
    }

    public void fetchManual(String trackId, ManualCallback callback) {
        if (trackId == null || trackId.isBlank()) {
            main.post(() -> callback.onComplete(ManualOutcome.NOT_FOUND_LYRICS));
            return;
        }
        executor.execute(() -> {
            LyricsEntity beforeLyrics = library.getLyricsBlocking(trackId);
            boolean hadLyrics = beforeLyrics != null;
            EnrichOutcome res;
            try {
                res = processTrack(trackId);
            } catch (Exception e) {
                ManualOutcome fallback = hadLyrics
                        ? ManualOutcome.NOT_FOUND_ROMAJI
                        : ManualOutcome.NOT_FOUND_LYRICS;
                main.post(() -> callback.onComplete(fallback));
                return;
            }
            if (res.lyricsAdded || res.romajiAdded) {
                notifyEnriched(trackId, res.lyricsAdded, res.romajiAdded);
            }
            final ManualOutcome outcome;
            if (res.lyricsAdded && res.romajiAdded) {
                outcome = ManualOutcome.LYRICS_AND_ROMAJI_ADDED;
            } else if (res.lyricsAdded) {
                outcome = ManualOutcome.LYRICS_ADDED;
            } else if (res.romajiAdded) {
                outcome = ManualOutcome.ROMAJI_ADDED;
            } else if (res.alreadyComplete) {
                outcome = ManualOutcome.ALREADY_COMPLETE;
            } else if (res.networkOrRateLimitError) {
                outcome = ManualOutcome.NETWORK_ERROR;
            } else {
                outcome = hadLyrics ? ManualOutcome.NOT_FOUND_ROMAJI : ManualOutcome.NOT_FOUND_LYRICS;
            }
            main.post(() -> callback.onComplete(outcome));
        });
    }

    private EnrichOutcome processTrack(String trackId) throws Exception {
        TrackEntity track = library.getTrackBlocking(trackId);
        if (track == null) return EnrichOutcome.EMPTY;

        double durationSec = track.sampleRate > 0
                ? (double) track.durationFrames / track.sampleRate
                : 0.0;

        LyricsEntity existingLyrics = library.getLyricsBlocking(trackId);
        boolean lyricsAdded = false;
        boolean romajiAdded = false;
        boolean netError = false;
        String cachedNeLrc = null;
        String cachedNeRomalrc = null;

        if (existingLyrics == null) {
            LyricsFetcher.FetchLyricsResult fetched = LyricsFetcher.fetchLyrics(
                    track.title, track.artist, durationSec);
            netError = fetched.networkOrRateLimitError;
            if (fetched.lyricsText != null) {
                LyricsEntity stored = library.storeAutoLyricsBlocking(trackId, fetched.lyricsText);
                if (stored != null) {
                    existingLyrics = stored;
                    lyricsAdded = true;
                    cachedNeLrc = fetched.neteaseLrc;
                    cachedNeRomalrc = fetched.neteaseRomalrc;
                    Log.i(TAG, "Auto lyrics saved track=" + trackId + " source=" + fetched.source);
                } else {
                    existingLyrics = library.getLyricsBlocking(trackId);
                }
            }
        }

        if (existingLyrics == null) {
            return new EnrichOutcome(false, false, netError, false);
        }

        List<LrcParser.Line> localLines = RomajiAligner.extractLyricLines(existingLyrics.rawText);
        if (!JapaneseDetector.isJapaneseLyrics(existingLyrics.rawText)) {
            return new EnrichOutcome(lyricsAdded, false, netError, !lyricsAdded);
        }
        if (library.hasAnyRomajiBlocking(track, localLines)) {
            return new EnrichOutcome(lyricsAdded, false, netError, !lyricsAdded);
        }

        Map<String, String> aligned = null;
        if (cachedNeRomalrc != null && cachedNeLrc != null) {
            aligned = RomajiAligner.align(localLines, cachedNeLrc, cachedNeRomalrc);
        }
        if (aligned == null || aligned.isEmpty()) {
            LyricsFetcher.FetchRomajiResult romaRes = LyricsFetcher.fetchNeteaseRomaji(
                    track.title, track.artist, durationSec, localLines);
            netError = netError || romaRes.networkOrRateLimitError;
            aligned = romaRes.lines;
        }

        if (aligned != null && !aligned.isEmpty()) {
            // Re-verify track still exists and local romaji hasn't appeared concurrently.
            if (library.getTrackBlocking(trackId) != null && !RomajiStore.exists(context, trackId)) {
                RomajiStore.save(context, trackId, "netease", aligned);
                romajiAdded = true;
                Log.i(TAG, "Romaji saved track=" + trackId + " lines=" + aligned.size());
            }
        }

        return new EnrichOutcome(lyricsAdded, romajiAdded, netError, false);
    }

    private void notifyEnriched(String trackId, boolean lyricsAdded, boolean romajiAdded) {
        main.post(() -> {
            for (Listener l : listeners) {
                l.onTrackEnriched(trackId, lyricsAdded, romajiAdded);
            }
        });
    }

    private static final class EnrichOutcome {
        static final EnrichOutcome EMPTY = new EnrichOutcome(false, false, false, false);
        final boolean lyricsAdded;
        final boolean romajiAdded;
        final boolean networkOrRateLimitError;
        final boolean alreadyComplete;

        EnrichOutcome(boolean lyricsAdded, boolean romajiAdded,
                      boolean networkOrRateLimitError, boolean alreadyComplete) {
            this.lyricsAdded = lyricsAdded;
            this.romajiAdded = romajiAdded;
            this.networkOrRateLimitError = networkOrRateLimitError;
            this.alreadyComplete = alreadyComplete;
        }
    }
}

package dev.kareoke.prototype;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AccompanimentJobs extends JobService {
    static final String READY = "dev.kareoke.prototype.action.ACCOMPANIMENT_READY";
    static final String FAILED = "dev.kareoke.prototype.action.ACCOMPANIMENT_FAILED";
    static final String TRACK_ID = "trackId";
    private static final String TAG = "KareokeAccompaniment";
    private static final int JOB_ID = 51987;
    private static final int MAX_ATTEMPTS = 3;
    private static boolean computerTransferActive;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile JobParameters running;

    private static File autoStateFile(Context context) {
        return new File(context.getFilesDir(), "accompaniment-auto.state");
    }

    private static File transferMarkerFile(Context context) {
        return new File(context.getCacheDir(), "computer-transfer-active");
    }

    private static File priorityTrackFile(Context context) {
        return new File(context.getFilesDir(), "accompaniment-priority.track");
    }

    private static boolean hasPriorityTrack(Context context) {
        File file = priorityTrackFile(context);
        return file.isFile() && file.length() > 0;
    }

    private static String readAndClearPriorityTrack(Context context) {
        File file = priorityTrackFile(context);
        if (!file.isFile()) return null;
        try {
            String value = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
            file.delete();
            return value.isEmpty() ? null : value;
        } catch (IOException ignored) {
            file.delete();
            return null;
        }
    }

    private static void writeAtomicUtf8(File target, String content) {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File staging = new File(target.getPath() + ".part");
        try {
            Files.write(staging.toPath(), content.getBytes(StandardCharsets.UTF_8));
            try {
                Os.rename(staging.getPath(), target.getPath());
            } catch (ErrnoException ignored) {
                Files.move(staging.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            Log.w(TAG, "cannot write state file " + target.getName(), error);
            if (staging.isFile()) staging.delete();
        }
    }

    public static boolean autoEnabled(Context context) {
        if (!AccompanimentModelStore.hasReadyModel(context)) return false;
        File state = autoStateFile(context);
        if (state.isFile()) {
            try {
                String value = new String(Files.readAllBytes(state.toPath()), StandardCharsets.UTF_8).trim();
                if (!value.isEmpty()) return !"0".equals(value);
            } catch (IOException ignored) {
            }
        }
        return context.getSharedPreferences("accompaniment-settings", Context.MODE_PRIVATE)
                .getBoolean("auto_generate", false);
    }

    public static synchronized void setAutoEnabled(Context context, boolean enabled) {
        boolean effective = enabled && AccompanimentModelStore.hasReadyModel(context);
        writeAtomicUtf8(autoStateFile(context), effective ? "1" : "0");
        context.getSharedPreferences("accompaniment-settings", Context.MODE_PRIVATE).edit()
                .putBoolean("auto_generate", effective).commit();
        if (effective) {
            AccompanimentModelStore.clearAllTrackFailures(context);
            request(context);
        } else {
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            if (scheduler != null) scheduler.cancel(JOB_ID);
        }
    }

    static synchronized void cancelAll(Context context) {
        File priority = priorityTrackFile(context);
        if (priority.isFile()) priority.delete();
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) scheduler.cancel(JOB_ID);
    }

    static synchronized void request(Context context) {
        if (computerTransferActive || isTransferMarkerActive(context)) return;
        if (!AccompanimentModelStore.hasReadyModel(context)) return;
        if (!autoEnabled(context) && !hasPriorityTrack(context)) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        try {
            if (scheduler.getPendingJob(JOB_ID) != null) return;
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, AccompanimentJobs.class))
                    .setPersisted(true)
                    .setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true)
                    .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_LINEAR)
                    .build();
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS)
                Log.w(TAG, "scheduler declined accompaniment job");
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "cannot schedule accompaniment job", unavailable);
        }
    }

    static synchronized void requestTrack(Context context, String trackId) {
        if (trackId == null || trackId.isBlank()) return;
        if (!AccompanimentModelStore.hasReadyModel(context)) return;
        AccompanimentModelStore.clearTrackFailed(context, trackId);
        writeAtomicUtf8(priorityTrackFile(context), trackId);
        request(context);
    }

    static synchronized void beginComputerTransfer(Context context) {
        computerTransferActive = true;
        writeAtomicUtf8(transferMarkerFile(context), Process.myPid() + "\n" + SystemClock.elapsedRealtime());
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) scheduler.cancel(JOB_ID);
    }

    static synchronized void endComputerTransfer(Context context) {
        computerTransferActive = false;
        File marker = transferMarkerFile(context);
        if (marker.isFile() && !marker.delete()) marker.deleteOnExit();
        request(context);
    }

    private static boolean isTransferMarkerActive(Context context) {
        File marker = transferMarkerFile(context);
        if (!marker.isFile()) return false;
        try {
            String raw = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8).trim();
            String[] lines = raw.split("\\R");
            if (lines.length >= 2) {
                int pid = Integer.parseInt(lines[0].trim());
                long startedAt = Long.parseLong(lines[1].trim());
                long age = SystemClock.elapsedRealtime() - startedAt;
                if (age >= 0 && age < 30L * 60_000L) {
                    if (pid == Process.myPid() || new File("/proc/" + pid).isDirectory()) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (marker.isFile() && !marker.delete()) marker.deleteOnExit();
        return false;
    }

    static String permission(Context context) {
        return context.getPackageName() + ".permission.ACCOMPANIMENT";
    }

    static boolean isScheduled(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        return scheduler != null && scheduler.getPendingJob(JOB_ID) != null;
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        LocaleUtil.init(this);
        AccompanimentModelStore.migrateLegacyIfPresent(this);
        if (isTransferMarkerActive(this)) return false;
        if (!AccompanimentModelStore.hasReadyModel(this)) return false;
        if (!autoEnabled(this) && !hasPriorityTrack(this)) return false;
        running = parameters;
        worker.execute(() -> run(parameters));
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        running = null;
        return true;
    }

    @Override public void onDestroy() {
        running = null;
        worker.shutdownNow();
        super.onDestroy();
    }

    private void run(JobParameters job) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        SharedPreferences attempts = getSharedPreferences("accompaniment-attempts", MODE_PRIVATE);
        Set<String> tried = new HashSet<>();
        LibraryRepository library = new LibraryRepository(this);
        boolean retry = false;
        try {
            TrackEntity track = nextTrack(library, attempts, tried);
            if (track != null && running == job && attempts.getInt(VocalModel.VERSION, 0) < MAX_ATTEMPTS) {
                try (VocalModel model = new VocalModel(this)) {
                    attempts.edit().remove(VocalModel.VERSION).apply();
                    while (track != null && running == job) {
                        tried.add(track.id);
                        retry |= !generate(job, model, library, track, attempts);
                        if (!autoEnabled(this)) break;
                        track = nextTrack(library, attempts, tried);
                    }
                }
            }
        } catch (Exception | LinkageError error) {
            int failures = attempts.getInt(VocalModel.VERSION, 0) + 1;
            attempts.edit().putInt(VocalModel.VERSION, failures).apply();
            retry = failures < MAX_ATTEMPTS;
            Log.e(TAG, "accompaniment worker failed", error);
        } finally {
            final boolean reschedule = retry;
            library.close();
            main.post(() -> {
                if (running != job) return;
                running = null;
                jobFinished(job, reschedule);
            });
        }
    }

    private TrackEntity nextTrack(LibraryRepository library, SharedPreferences attempts, Set<String> tried) {
        String priorityId = readAndClearPriorityTrack(this);
        String currentId = library.currentTrackIdBlocking();
        List<TrackEntity> allTracks = library.listTracksBlocking();
        if (priorityId != null) {
            for (TrackEntity track : allTracks) {
                if (priorityId.equals(track.id) && !LibraryRepository.isAccompanimentName(track.displayName)
                        && !tried.contains(track.id) && !LibraryRepository.accompanimentFile(this, track.id).isFile()) {
                    attempts.edit().remove(attemptKey(track)).apply();
                    return track;
                }
            }
        }
        if (!autoEnabled(this)) return null;
        TrackEntity next = null;
        for (TrackEntity track : allTracks) {
            if (LibraryRepository.isAccompanimentName(track.displayName) || tried.contains(track.id) || LibraryRepository.accompanimentFile(this, track.id).isFile() ||
                    attempts.getInt(attemptKey(track), 0) >= MAX_ATTEMPTS) continue;
            if (track.id.equals(currentId)) return track;
            if (next == null) next = track;
        }
        return next;
    }

    private boolean generate(JobParameters job, VocalModel model, LibraryRepository library,
                             TrackEntity track, SharedPreferences attempts) {
        final long started = SystemClock.elapsedRealtime();
        String key = attemptKey(track);
        int previous = attempts.getInt(key, 0);
        attempts.edit().putInt(key, previous + 1).commit();
        File staging = null;
        AudioDecoder.Result source = null;
        try {
            Log.i(TAG, "generation started track=" + track.id + " rate=" + track.sampleRate);
            AccompanimentModelStore.clearTrackFailed(this, track.id);
            AccompanimentProgress.write(this, track.id, 0);
            staging = library.generationFile(track);
            source = library.prepareForGeneration(track);
            model.generate(source, staging, () -> running != job,
                    percent -> AccompanimentProgress.write(this, track.id, percent));
            if (running != job) throw new CancellationException();
            if (library.publishGenerated(track, source, staging)) {
                ready(track.id);
                Log.i(TAG, "generation completed track=" + track.id + " frames=" + source.durationFrames +
                        " elapsed_ms=" + (SystemClock.elapsedRealtime() - started));
            }
            attempts.edit().remove(key).apply();
            return true;
        } catch (CancellationException canceled) {
            attempts.edit().putInt(key, previous).apply();
            return false;
        } catch (Exception error) {
            Log.w(TAG, "generation failed track=" + track.id, error);
            boolean exhausted = previous + 1 >= MAX_ATTEMPTS;
            if (exhausted) {
                AccompanimentModelStore.markTrackFailed(this, track.id, error.getMessage());
                notifyFailed(this, track.id);
            }
            return exhausted;
        } finally {
            AccompanimentProgress.clear(this);
            if (staging != null && staging.isFile() && !staging.delete()) staging.deleteOnExit();
            if (source != null && !"flac".equals(source.format) && !"wav".equals(source.format))
                source.playableFile.delete();
        }
    }

    private String attemptKey(TrackEntity track) {
        return VocalModel.VERSION + "." + track.id;
    }

    private void ready(String trackId) {
        notifyReady(this, trackId);
    }

    static void notifyReady(Context context, String trackId) {
        context.sendBroadcast(new Intent(READY).setPackage(context.getPackageName()).putExtra(TRACK_ID, trackId),
                permission(context));
    }

    static void notifyFailed(Context context, String trackId) {
        context.sendBroadcast(new Intent(FAILED).setPackage(context.getPackageName()).putExtra(TRACK_ID, trackId),
                permission(context));
    }
}

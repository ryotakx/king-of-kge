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
import android.util.Log;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AccompanimentJobs extends JobService {
    static final String READY = "dev.kareoke.prototype.action.ACCOMPANIMENT_READY";
    static final String TRACK_ID = "trackId";
    private static final String TAG = "KareokeAccompaniment";
    private static final int JOB_ID = 51987;
    private static final int MAX_ATTEMPTS = 3;
    private static boolean computerTransferActive;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile JobParameters running;

    @SuppressWarnings("deprecation")
    public static boolean autoEnabled(Context context) {
        return context.getSharedPreferences("accompaniment-settings", Context.MODE_MULTI_PROCESS)
                .getBoolean("auto_generate", true);
    }

    public static synchronized void setAutoEnabled(Context context, boolean enabled) {
        context.getSharedPreferences("accompaniment-settings", Context.MODE_PRIVATE).edit()
                .putBoolean("auto_generate", enabled).commit();
        if (enabled) request(context);
        else {
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            if (scheduler != null) scheduler.cancel(JOB_ID);
        }
    }

    static synchronized void request(Context context) {
        if (computerTransferActive || !autoEnabled(context)) return;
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

    static synchronized void beginComputerTransfer(Context context) {
        computerTransferActive = true;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) scheduler.cancel(JOB_ID);
    }

    static synchronized void endComputerTransfer(Context context) {
        computerTransferActive = false;
        request(context);
    }

    static String permission(Context context) {
        return context.getPackageName() + ".permission.ACCOMPANIMENT";
    }

    static boolean isScheduled(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        return scheduler != null && scheduler.getPendingJob(JOB_ID) != null;
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        if (!autoEnabled(this)) return false;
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
        String currentId = library.currentTrackIdBlocking();
        TrackEntity next = null;
        for (TrackEntity track : library.listTracksBlocking()) {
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
            return previous + 1 >= MAX_ATTEMPTS;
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
}

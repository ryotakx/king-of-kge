package dev.kareoke.prototype;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.Closeable;
import java.io.File;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Serializes audio commands, DSP work and AudioTrack writes on one worker thread.
 * Source positions are integer frames in the decoded source timeline.
 */
public final class PlaybackController implements Closeable {
    public enum State { EMPTY, READY, PLAYING, WAITING, PAUSED, COMPLETE, ERROR }

    interface Listener {
        void onState(StateSnapshot state);
        void onError(String message);
    }

    public static final class StateSnapshot {
        public final State state;
        public final long positionFrames;
        public final long durationFrames;
        public final int sampleRate;
        public final double semitones;
        public final double speed;
        public final boolean loopEnabled;
        public final long loopStartFrames;
        public final long loopEndFrames;
        public final long leadFrames;
        public final long gapMs;
        public final int targetRounds;
        public final int completedRounds;
        public final String trackId;
        public final boolean accompanimentAvailable;
        public final boolean accompanimentSelected;
        public final float accompanimentMix;
        public final boolean vocalSolo;
        public final String message;

        StateSnapshot(State state, long positionFrames, long durationFrames, int sampleRate,
                      double semitones, double speed, boolean loopEnabled,
                      long loopStartFrames, long loopEndFrames, long leadFrames, long gapMs,
                      int targetRounds, int completedRounds, String trackId,
                      boolean accompanimentAvailable, float accompanimentMix,
                      String message) {
            this(state, positionFrames, durationFrames, sampleRate, semitones, speed, loopEnabled,
                    loopStartFrames, loopEndFrames, leadFrames, gapMs, targetRounds, completedRounds,
                    trackId, accompanimentAvailable, accompanimentMix, false, message);
        }

        StateSnapshot(State state, long positionFrames, long durationFrames, int sampleRate,
                      double semitones, double speed, boolean loopEnabled,
                      long loopStartFrames, long loopEndFrames, long leadFrames, long gapMs,
                      int targetRounds, int completedRounds, String trackId,
                      boolean accompanimentAvailable, float accompanimentMix,
                      boolean vocalSolo, String message) {
            this.state = state;
            this.positionFrames = positionFrames;
            this.durationFrames = durationFrames;
            this.sampleRate = sampleRate;
            this.semitones = semitones;
            this.speed = speed;
            this.loopEnabled = loopEnabled;
            this.loopStartFrames = loopStartFrames;
            this.loopEndFrames = loopEndFrames;
            this.leadFrames = leadFrames;
            this.gapMs = gapMs;
            this.targetRounds = targetRounds;
            this.completedRounds = completedRounds;
            this.trackId = trackId;
            this.accompanimentAvailable = accompanimentAvailable;
            this.accompanimentMix = accompanimentMix;
            this.vocalSolo = vocalSolo;
            this.accompanimentSelected = !vocalSolo && accompanimentMix > 0.005f;
            this.message = message;
        }

        public boolean isPlayingIntent() {
            return state == State.PLAYING || state == State.WAITING;
        }

        public int vocalPercent() {
            return Math.max(0, Math.min(100, Math.round((1.0f - accompanimentMix) * 100.0f)));
        }
    }

    private static final String TAG = "KareokePlayback";
    private static final long UPDATE_INTERVAL_MS = 100;
    private static final int AUDIO_BUFFER_FRAMES = 8_192;
    private final LinkedBlockingQueue<Runnable> commands = new LinkedBlockingQueue<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Listener listener;
    private final Thread worker;
    private volatile boolean closed;

    private long engine;
    private String trackId;
    private boolean accompanimentAvailable;
    private float accompanimentMix;
    private boolean vocalSolo;
    private AudioTrack output;
    private int sampleRate;
    private long durationFrames;
    private long currentFrame;
    private long segmentStart;
    private long segmentEnd;
    private long anchorSourceFrame;
    private long anchorOutputFrames;
    private double anchorSpeed = 1.0;
    private long writtenFrames;
    private long generation;
    private long lastUpdateMs;
    private long segmentWallStartMs;
    private long lastDiagnosticMs;
    private long waitUntilMs;
    private long waitRemainingMs;
    private boolean pausedDuringGap;
    private double semitones;
    private double speed = 1.0;
    private volatile boolean silent;
    private boolean countSegmentOnBoundary;
    private boolean loopEnabled;
    private long loopStart;
    private long loopEnd;
    private long leadFrames;
    private long gapMs;
    private int targetRounds;
    private int completedRounds;
    private State state = State.EMPTY;
    private String message;
    private final float[] samples = new float[1024];
    private final long[] nativeStats = new long[5];
    private final AudioTimestamp audioTimestamp = new AudioTimestamp();

    PlaybackController(Listener listener) {
        this(null, listener);
    }

    PlaybackController(Context context, Listener listener) {
        this.context = context == null ? null : context.getApplicationContext();
        this.listener = listener;
        this.message = str(R.string.msg_select_audio, "请选择音频");
        worker = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            runCommands();
        }, "kareoke-playback");
        worker.start();
    }

    private String str(int resId, String fallback, Object... args) {
        if (context == null) {
            return args.length == 0 ? fallback : String.format(java.util.Locale.US, fallback, args);
        }
        return LocaleUtil.localized(context).getString(resId, args);
    }

    void load(File file) {
        load(file, null, null);
    }

    void load(File file, String trackId, File accompaniment) {
        enqueue(() -> loadOnWorker(file, trackId, accompaniment));
    }

    void unload() {
        enqueue(() -> {
            clearTrack();
            state = State.EMPTY;
            message = str(R.string.msg_select_audio, "请选择音频");
            postState();
        });
    }

    void attachAccompaniment(String trackId, File file) {
        enqueue(() -> {
            if (!trackId.equals(this.trackId) || engine == 0) return;
            attachAccompanimentOnWorker(file);
            postState();
        });
    }

    void toggleAccompaniment(String trackId) {
        enqueue(() -> applyAccompanimentMixOnWorker(trackId, accompanimentMix > 0.5f ? 0.0f : 1.0f));
    }

    void setAccompanimentMix(String trackId, float mix) {
        enqueue(() -> applyAccompanimentMixOnWorker(trackId, mix));
    }

    void setVocalSolo(String trackId, boolean enabled) {
        enqueue(() -> applyVocalSoloOnWorker(trackId, enabled));
    }

    private void applyAccompanimentMixOnWorker(String trackId, float mix) {
        if (trackId == null || !trackId.equals(this.trackId) || !accompanimentAvailable || engine == 0) return;
        accompanimentMix = Float.isFinite(mix) ? Math.max(0.0f, Math.min(1.0f, mix)) : 0.0f;
        NativeEngine.setAccompanimentMix(engine, accompanimentMix);
        Log.i(TAG, "audioSource mix=" + accompanimentMix +
                " state=" + state + " position=" + displayPosition() +
                " generation=" + generation + " completedRounds=" + completedRounds);
        postState();
    }

    private void applyVocalSoloOnWorker(String trackId, boolean enabled) {
        if (trackId == null || !trackId.equals(this.trackId) || !accompanimentAvailable || engine == 0) return;
        vocalSolo = enabled;
        NativeEngine.setVocalSolo(engine, vocalSolo);
        postState();
    }

    void afterPendingCommands(Runnable callback) { enqueue(() -> mainHandler.post(callback)); }

    void play() {
        enqueue(this::playOnWorker);
    }

    void pause() {
        enqueue(this::pauseOnWorker);
    }

    void togglePlayPause() {
        enqueue(() -> {
            if (state == State.PLAYING || state == State.WAITING) pauseOnWorker();
            else playOnWorker();
        });
    }

    void stop() {
        enqueue(() -> {
            releaseAudioBufferOnly();
            currentFrame = 0;
            completedRounds = 0;
            waitRemainingMs = 0;
            pausedDuringGap = false;
            state = engine == 0 ? State.EMPTY : State.READY;
            message = engine == 0 ? str(R.string.msg_select_audio, "请选择音频") : str(R.string.msg_stopped, "已停止");
            postState();
        });
    }

    void seekToFrame(long frame) {
        enqueue(() -> seekOnWorker(frame));
    }

    void seekBySeconds(double seconds) {
        enqueue(() -> seekOnWorker(currentFrame + Math.round(seconds * sampleRate)));
    }

    void setParameters(double newSemitones, double newSpeed) {
        enqueue(() -> {
            if (engine == 0) return;
            validateParameters(newSemitones, newSpeed);
            if (semitones == newSemitones && speed == newSpeed) return;
            if (state == State.PLAYING && output != null) {
                long played = currentPlayedOutputFrames();
                anchorSourceFrame = currentSourceFrame(played);
                anchorOutputFrames = played;
                anchorSpeed = newSpeed;
                currentFrame = anchorSourceFrame;
            } else {
                anchorSpeed = newSpeed;
            }
            semitones = newSemitones;
            speed = newSpeed;
            if (state == State.PLAYING || state == State.PAUSED) {
                NativeEngine.setPitchAndSpeed(engine, semitones, speed);
                if (state == State.PLAYING) {
                    message = loopEnabled
                            ? str(R.string.msg_playing_loop_round, "循环中：第 %d 轮", completedRounds + 1)
                            : str(R.string.msg_playing_status, "播放中：%1$s，%2$s 倍速", formatSemitones(semitones), String.valueOf(speed));
                }
                postState();
            } else {
                restartForCommand();
            }
        });
    }

    void setLoop(long aFrame, long bFrame, double leadSeconds, double gapSeconds, int rounds) {
        enqueue(() -> {
            if (engine == 0) throw new IllegalArgumentException(str(R.string.msg_import_audio_first, "请先导入音频"));
            long newLead = Math.round(leadSeconds * sampleRate);
            long newGap = Math.round(gapSeconds * 1000.0);
            long minLength = Math.round(0.5 * sampleRate);
            if (aFrame < 0 || bFrame > durationFrames || bFrame - aFrame < minLength)
                throw new IllegalArgumentException(str(R.string.msg_invalid_loop_range, "AB 范围无效：B 必须在 A 后至少 0.5 秒"));
            if (newLead < 0 || newLead > 3L * sampleRate)
                throw new IllegalArgumentException(str(R.string.msg_invalid_lead, "提前播放需为 0～3 秒"));
            if (newGap < 0 || newGap > 5000)
                throw new IllegalArgumentException(str(R.string.msg_invalid_gap, "轮次间停顿需为 0～5 秒"));
            if (rounds < 0) throw new IllegalArgumentException(str(R.string.msg_invalid_rounds, "轮数不能为负数"));
            loopStart = aFrame;
            loopEnd = bFrame;
            leadFrames = newLead;
            gapMs = newGap;
            targetRounds = rounds;
            completedRounds = 0;
            loopEnabled = true;
            currentFrame = Math.max(0, loopStart - leadFrames);
            waitRemainingMs = 0;
            pausedDuringGap = false;
            restartForCommand();
        });
    }

    void clearLoop() {
        enqueue(() -> {
            if (!loopEnabled) return;
            boolean wasPlaying = state == State.PLAYING || state == State.WAITING;
            if (state == State.WAITING) currentFrame = loopEnd;
            loopEnabled = false;
            waitRemainingMs = 0;
            pausedDuringGap = false;
            if (wasPlaying) startSegmentAt(currentFrame, false);
            else {
                releaseAudioBufferOnly();
                state = engine == 0 ? State.EMPTY : State.PAUSED;
                postState();
            }
        });
    }

    void setSilent(boolean silent) {
        this.silent = silent;
        enqueue(() -> {
            if (output != null) {
                try {
                    output.setVolume(this.silent ? 0.0f : 1.0f);
                } catch (IllegalStateException ignored) { }
            }
        });
    }

    private void enqueue(Runnable command) {
        if (closed) return;
        commands.offer(() -> {
            try {
                command.run();
            } catch (IllegalArgumentException error) {
                String text = error.getMessage() == null ? str(R.string.msg_invalid_params, "参数无效") : error.getMessage();
                mainHandler.post(() -> listener.onError(text));
            } catch (Exception error) {
                fail(error);
            }
        });
    }

    private void runCommands() {
        try {
            while (!closed) {
                try {
                    Runnable command = state == State.PLAYING
                            ? commands.poll()
                            : commands.poll(20, TimeUnit.MILLISECONDS);
                    while (command != null) {
                        command.run();
                        command = commands.poll();
                    }
                    if (state == State.PLAYING) pumpAudio();
                    else if (state == State.WAITING) updateWait();
                } catch (InterruptedException interrupted) {
                    if (closed) break;
                } catch (Exception error) {
                    fail(error);
                }
            }
        } finally {
            if (engine != 0) NativeEngine.close(engine);
            engine = 0;
            releaseOutput();
        }
    }

    private void clearTrack() {
        releaseOutput();
        if (engine != 0) NativeEngine.close(engine);
        engine = 0;
        trackId = null;
        accompanimentAvailable = false;
        accompanimentMix = 0.0f;
        vocalSolo = false;
        sampleRate = 0;
        durationFrames = 0;
        currentFrame = 0;
        anchorSourceFrame = 0;
        anchorOutputFrames = 0;
        anchorSpeed = 1.0;
        loopEnabled = false;
        loopStart = 0; loopEnd = 0; leadFrames = 0; gapMs = 0; targetRounds = 0;
        completedRounds = 0;
        waitRemainingMs = 0;
        pausedDuringGap = false;
        semitones = 0;
        speed = 1;
    }

    private void loadOnWorker(File file, String id, File accompaniment) {
        Log.i(TAG, "load begin " + file.getName());
        clearTrack();
        trackId = id;
        message = str(R.string.msg_loading_audio, "正在读取音频…");
        state = State.READY;
        postState();

        engine = NativeEngine.open(file.getAbsolutePath());
        sampleRate = NativeEngine.rate(engine);
        durationFrames = NativeEngine.totalFrames(engine);
        if (durationFrames <= 0) throw new IllegalStateException(str(R.string.msg_invalid_duration, "音频长度无效"));
        int minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT);
        if (minimum <= 0) throw new IllegalStateException(str(R.string.msg_no_float_output, "设备不支持浮点输出"));
        output = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build())
                .setBufferSizeInBytes(Math.max(minimum, AUDIO_BUFFER_FRAMES * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        if (output.getState() != AudioTrack.STATE_INITIALIZED)
            throw new IllegalStateException(str(R.string.msg_audio_init_failed, "音频设备初始化失败"));
        if (accompaniment != null && accompaniment.isFile()) attachAccompanimentOnWorker(accompaniment);
        if (silent) output.setVolume(0);
        state = State.READY;
        message = str(R.string.msg_audio_ready, "音频已就绪，可以播放");
        Log.i(TAG, "load ready rate=" + sampleRate + " frames=" + durationFrames);
        postState();
    }

    private void attachAccompanimentOnWorker(File file) {
        try {
            NativeEngine.attachAccompaniment(engine, file.getAbsolutePath());
            accompanimentAvailable = true;
            NativeEngine.setVocalSolo(engine, vocalSolo);
            Log.i(TAG, "accompaniment attached " + file.getName());
        } catch (IllegalStateException error) {
            Log.w(TAG, "cannot open accompaniment", error);
            mainHandler.post(() -> listener.onError(str(R.string.msg_accomp_unreadable_orig, "伴奏无法读取，仍可播放原唱")));
        }
    }

    private void playOnWorker() {
        Log.i(TAG, "play requested state=" + state + " engine=" + engine + " output=" + output);
        if (engine == 0 || output == null) throw new IllegalArgumentException(str(R.string.msg_import_audio_first, "请先导入音频"));
        if (state == State.PLAYING) return;
        if (pausedDuringGap) {
            pausedDuringGap = false;
            state = State.WAITING;
            waitUntilMs = SystemClock.elapsedRealtime() + waitRemainingMs;
            updateWait();
            postState();
            return;
        }
        boolean finishedAllRounds = loopEnabled && targetRounds > 0 && completedRounds >= targetRounds;
        if (loopEnabled && (finishedAllRounds || state == State.COMPLETE || currentFrame >= loopEnd)) {
            if (finishedAllRounds || state == State.COMPLETE) completedRounds = 0;
            currentFrame = Math.max(0, loopStart - leadFrames);
            startSegmentAt(currentFrame, true);
            return;
        }
        if (currentFrame >= durationFrames) {
            currentFrame = loopEnabled ? Math.max(0, loopStart - leadFrames) : 0;
            startSegmentAt(currentFrame, loopEnabled);
            return;
        }
        boolean countBoundary = loopEnabled
                && (currentFrame <= loopStart || (state == State.PAUSED && countSegmentOnBoundary));
        startSegmentAt(currentFrame, countBoundary);
    }

    private void pauseOnWorker() {
        if (engine == 0 || output == null) return;
        if (state != State.PLAYING && state != State.WAITING) return;
        if (state == State.WAITING) {
            waitRemainingMs = Math.max(0, waitUntilMs - SystemClock.elapsedRealtime());
            pausedDuringGap = true;
        } else if (state == State.PLAYING) {
            updatePositionFromPlaybackHead();
        }
        releaseAudioBufferOnly();
        state = State.PAUSED;
        message = str(R.string.msg_paused, "已暂停");
        postState();
    }

    private void seekOnWorker(long requestedFrame) {
        if (engine == 0) return;
        boolean wasPlaying = state == State.PLAYING || state == State.WAITING;
        long frame = Math.max(0, Math.min(durationFrames, requestedFrame));
        releaseAudioBufferOnly();
        currentFrame = frame;
        waitRemainingMs = 0;
        pausedDuringGap = false;
        if (loopEnabled && (frame < Math.max(0, loopStart - leadFrames) || frame >= loopEnd)) {
            loopEnabled = false;
            message = str(R.string.msg_loop_exited_seek, "已跳到循环范围外，循环已退出");
        } else {
            if (loopEnabled && frame > loopStart) countSegmentOnBoundary = false;
            message = wasPlaying ? str(R.string.msg_seeking, "正在跳转…") : str(R.string.msg_seeked, "已定位");
        }
        if (wasPlaying) startSegmentAt(frame, false);
        else {
            state = State.PAUSED;
            postState();
        }
    }

    private void restartForCommand() {
        if (state == State.WAITING || pausedDuringGap) {
            message = str(R.string.msg_params_next_round, "参数已应用，将在下一轮生效");
            postState();
            return;
        }
        boolean wasPlaying = state == State.PLAYING || state == State.WAITING;
        releaseAudioBufferOnly();
        pausedDuringGap = false;
        if (loopEnabled) {
            if (currentFrame < loopStart || currentFrame >= loopEnd) {
                currentFrame = Math.max(0, loopStart - leadFrames);
                if (wasPlaying) startSegmentAt(currentFrame, true);
                else {
                    state = State.PAUSED;
                    postState();
                }
            } else if (wasPlaying) {
                startSegmentAt(currentFrame, false);
            } else {
                state = State.PAUSED;
                postState();
            }
        } else if (wasPlaying) {
            startSegmentAt(currentFrame, false);
        } else {
            state = State.PAUSED;
            postState();
        }
    }

    private void startSegmentAt(long startFrame, boolean countBoundary) {
        if (startFrame >= durationFrames) startFrame = 0;
        segmentStart = Math.max(0, Math.min(startFrame, durationFrames - 1));
        segmentEnd = loopEnabled ? loopEnd : durationFrames;
        if (segmentStart >= segmentEnd) segmentStart = Math.max(0, segmentEnd - 1);
        NativeEngine.configure(engine, segmentStart, segmentEnd, semitones, speed);
        Log.i(TAG, "segment start=" + segmentStart + " end=" + segmentEnd +
                " semitones=" + semitones + " speed=" + speed);
        generation++;
        writtenFrames = 0;
        anchorSourceFrame = segmentStart;
        anchorOutputFrames = 0;
        anchorSpeed = speed;
        segmentWallStartMs = lastDiagnosticMs = SystemClock.elapsedRealtime();
        countSegmentOnBoundary = countBoundary;
        currentFrame = segmentStart;
        releaseAudioBufferOnly();
        if (silent) output.setVolume(0);
        else output.setVolume(1);
        output.play();
        state = State.PLAYING;
        message = loopEnabled
                ? str(R.string.msg_playing_loop_round, "循环中：第 %d 轮", completedRounds + 1)
                : str(R.string.msg_playing_status, "播放中：%1$s，%2$s 倍速", formatSemitones(semitones), String.valueOf(speed));
        postState();
    }

    private void pumpAudio() {
        int frames = NativeEngine.render(engine, samples);
        if (accompanimentAvailable && !NativeEngine.hasAccompaniment(engine)) {
            accompanimentAvailable = false;
            accompanimentMix = 0.0f;
            vocalSolo = false;
            mainHandler.post(() -> listener.onError(str(R.string.msg_accomp_read_failed_orig, "伴奏读取失败，已切回原唱")));
            postState();
        }
        if (frames > 0) {
            writeBlock(frames);
            long now = SystemClock.elapsedRealtime();
            if (now - lastDiagnosticMs >= 1000) {
                NativeEngine.stats(engine, nativeStats);
                long wallMs = now - segmentWallStartMs;
                long played = Integer.toUnsignedLong(output.getPlaybackHeadPosition());
                Log.i(TAG, "diag wall_ms=" + wallMs + " written=" + writtenFrames +
                        " played=" + played + " input=" + nativeStats[0] +
                        " dsp_output=" + nativeStats[1] +
                        " process_ms=" + (nativeStats[2] / 1_000_000) +
                        " max_process_us=" + (nativeStats[3] / 1_000) +
                        " decode_ms=" + (nativeStats[4] / 1_000_000) +
                        " track_rate=" + output.getPlaybackRate() +
                        " playback_speed=" + output.getPlaybackParams().getSpeed() +
                        " playback_pitch=" + output.getPlaybackParams().getPitch() +
                        " buffer_frames=" + output.getBufferSizeInFrames() +
                        " capacity_frames=" + output.getBufferCapacityInFrames() +
                        " underruns=" + output.getUnderrunCount());
                lastDiagnosticMs = now;
            }
            if (now - lastUpdateMs >= UPDATE_INTERVAL_MS) {
                updatePositionFromPlaybackHead();
                postState();
            }
            return;
        }
        if (frames < 0) finishSegment();
    }

    private void writeBlock(int frames) {
        int offset = 0;
        int count = frames * 2;
        int zeroWrites = 0;
        while (offset < count && !closed) {
            int written = output.write(samples, offset, count - offset, AudioTrack.WRITE_BLOCKING);
            if (written == 0 && ++zeroWrites <= 100) {
                try { Thread.sleep(1); } catch (InterruptedException interrupted) { if (closed) return; }
                continue;
            }
            if (closed) return;
            if (written <= 0 || written % 2 != 0)
                throw new IllegalStateException(str(R.string.msg_audio_write_failed, "音频写入失败：%d", written));
            zeroWrites = 0;
            offset += written;
            writtenFrames += written / 2;
        }
    }

    private void finishSegment() {
        long finishingGeneration = generation;
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (!closed && Integer.toUnsignedLong(output.getPlaybackHeadPosition()) < writtenFrames &&
                SystemClock.elapsedRealtime() < deadline) {
            Runnable command = commands.poll();
            if (command != null) {
                command.run();
                if (closed || generation != finishingGeneration || state != State.PLAYING) return;
            }
            try { Thread.sleep(10); } catch (InterruptedException ignored) { if (closed) return; }
        }
        if (closed) return;
        releaseAudioBufferOnly();
        currentFrame = segmentEnd;
        Log.i(TAG, "segmentComplete generation=" + generation + " rate=" + sampleRate +
                " source_start=" + segmentStart + " source_end=" + segmentEnd +
                " output_frames=" + writtenFrames + " semitones=" + semitones +
                " speed=" + speed + " silent=" + silent);
        if (!loopEnabled) {
            state = State.COMPLETE;
            message = str(R.string.msg_playback_complete, "播放完成");
            Log.i(TAG, "playbackComplete completedRounds=" + completedRounds +
                    " loop=false");
            postState();
            return;
        }
        if (countSegmentOnBoundary) completedRounds++;
        countSegmentOnBoundary = false;
        if (targetRounds > 0 && completedRounds >= targetRounds) {
            state = State.COMPLETE;
            message = str(R.string.msg_completed_rounds, "已完成 %d 轮", completedRounds);
            Log.i(TAG, "playbackComplete completedRounds=" + completedRounds +
                    " targetRounds=" + targetRounds + " loop=true");
            postState();
            return;
        }
        waitRemainingMs = gapMs;
        pausedDuringGap = false;
        waitUntilMs = SystemClock.elapsedRealtime() + waitRemainingMs;
        state = State.WAITING;
        message = waitRemainingMs > 0
                ? str(R.string.practice_loop_waiting_rounds, "轮次间停顿…")
                : str(R.string.msg_preparing_next_round, "准备下一轮…");
        postState();
        updateWait();
    }

    private void updateWait() {
        if (state != State.WAITING) return;
        long now = SystemClock.elapsedRealtime();
        if (now < waitUntilMs) {
            if (now - lastUpdateMs >= UPDATE_INTERVAL_MS) postState();
            return;
        }
        currentFrame = Math.max(0, loopStart - leadFrames);
        pausedDuringGap = false;
        startSegmentAt(currentFrame, true);
    }

    private void releaseOutput() {
        releaseAudioBufferOnly();
        if (output != null) {
            output.release();
            output = null;
        }
    }

    private void releaseAudioBufferOnly() {
        if (output == null) return;
        try { output.pause(); output.flush(); } catch (IllegalStateException ignored) { }
    }

    private long currentPlayedOutputFrames() {
        if (output == null) return 0;
        if (output.getTimestamp(audioTimestamp)) {
            long deltaNs = Math.max(0L, Math.min(200_000_000L, System.nanoTime() - audioTimestamp.nanoTime));
            long deltaFrames = (deltaNs * Math.max(1, sampleRate)) / 1_000_000_000L;
            return Math.min(writtenFrames, Math.max(0L, audioTimestamp.framePosition + deltaFrames));
        }
        return Integer.toUnsignedLong(output.getPlaybackHeadPosition());
    }

    private long currentSourceFrame(long playedOutputFrames) {
        long deltaOut = Math.max(0L, playedOutputFrames - anchorOutputFrames);
        long sourceElapsed = Math.round(deltaOut * anchorSpeed);
        return Math.min(segmentEnd, anchorSourceFrame + sourceElapsed);
    }

    private void updatePositionFromPlaybackHead() {
        if (output == null || state != State.PLAYING) return;
        currentFrame = currentSourceFrame(currentPlayedOutputFrames());
    }

    private long displayPosition() {
        if (output != null && state == State.PLAYING) {
            return currentSourceFrame(currentPlayedOutputFrames());
        }
        return currentFrame;
    }

    private void postState() {
        long now = SystemClock.elapsedRealtime();
        if (state != State.PLAYING && state != State.WAITING) lastUpdateMs = now;
        else lastUpdateMs = now;
        StateSnapshot snapshot = new StateSnapshot(state, displayPosition(), durationFrames,
                sampleRate, semitones, speed, loopEnabled, loopStart, loopEnd, leadFrames,
                gapMs, targetRounds, completedRounds, trackId, accompanimentAvailable,
                accompanimentMix, vocalSolo, message);
        mainHandler.post(() -> listener.onState(snapshot));
    }

    private void fail(Exception error) {
        Log.e(TAG, "playback command failed", error);
        releaseOutput();
        if (engine != 0) NativeEngine.close(engine);
        engine = 0;
        state = State.ERROR;
        accompanimentAvailable = false;
        accompanimentMix = 0.0f;
        vocalSolo = false;
        message = error.getMessage() == null ? str(R.string.msg_audio_error, "音频错误") : error.getMessage();
        String text = message;
        postState();
        mainHandler.post(() -> listener.onError(text));
    }

    private void validateParameters(double pitch, double rate) {
        if (!Double.isFinite(pitch) || pitch < -6 || pitch > 6 || pitch != Math.rint(pitch))
            throw new IllegalArgumentException(str(R.string.msg_invalid_pitch, "半音需为 -6～+6 的整数"));
        if (!Double.isFinite(rate) || rate < 0.5 || rate > 1.25)
            throw new IllegalArgumentException(str(R.string.msg_invalid_speed, "速度需为 0.5～1.25"));
    }

    private String formatSemitones(double value) {
        if (value == 0) return str(R.string.pitch_original, "原调");
        return value > 0
                ? str(R.string.pitch_up_fmt, "升 %d 半音", Math.abs((int) value))
                : str(R.string.pitch_down_fmt, "降 %d 半音", Math.abs((int) value));
    }

    @Override public void close() {
        Log.i(TAG, "controller close state=" + state + " engine=" + engine);
        closed = true;
        worker.interrupt();
        try { worker.join(5000); } catch (InterruptedException ignored) { }
        if (worker.isAlive()) Log.e(TAG, "playback worker did not stop within 5 seconds");
    }
}

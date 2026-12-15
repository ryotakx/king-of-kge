package dev.kareoke.prototype;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Owns playback independently of MainActivity and exposes media controls through
 * a native MediaSession. This prototype intentionally does not route audio
 * through Media3/ExoPlayer, because the custom DSP has its own timing model.
 */
public final class PlaybackService extends Service
        implements PlaybackController.Listener {
    public interface Listener {
        void onState(PlaybackController.StateSnapshot state);
        void onError(String message);
        default void onSkipTrack(int delta) {}
        default void onTrackCompleted() {}
    }

    public final class LocalBinder extends Binder {
        public PlaybackService getService() {
            return PlaybackService.this;
        }
    }

    public static final String ACTION_PLAY = "dev.kareoke.prototype.action.PLAY";
    public static final String ACTION_PAUSE = "dev.kareoke.prototype.action.PAUSE";
    public static final String ACTION_TOGGLE = "dev.kareoke.prototype.action.TOGGLE";
    public static final String ACTION_STOP = "dev.kareoke.prototype.action.STOP";
    public static final String ACTION_PREV = "dev.kareoke.prototype.action.PREV";
    public static final String ACTION_NEXT = "dev.kareoke.prototype.action.NEXT";
    private static final String CHANNEL_ID = "kareoke-playback";
    private static final int NOTIFICATION_ID = 2001;
    private static final long WAKE_LOCK_TIMEOUT_MS = 2L * 60L * 60L * 1000L;

    private final LocalBinder binder = new LocalBinder();
    private PlaybackController controller;
    private PlaybackController.StateSnapshot snapshot;
    private Listener listener;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private MediaSession mediaSession;
    private PowerManager.WakeLock wakeLock;
    private NotificationManager notificationManager;
    private boolean noisyRegistered;
    private boolean resumeOnFocusGain;
    private boolean userPaused = true;
    private boolean silent;
    private boolean foreground;
    private boolean lastNotifyPlaying;
    private boolean lastNotifyCanSkip;
    private String lastNotifyTitle;
    private String lastNotifyText;
    private String trackTitle;
    private String trackArtist;
    private String metadataTrackId;
    private long metadataDurationFrames = -1;
    private boolean canSkipTracks = false;
    private PlaybackEndMode playbackEndMode = PlaybackEndMode.STOP;
    private boolean handledCompletion = false;
    private String completedTrackId;

    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            resumeOnFocusGain = false;
            userPaused = true;
            controller.pause();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            boolean shouldResume = resumeOnFocusGain
                    || (snapshot != null && snapshot.isPlayingIntent() && !userPaused);
            resumeOnFocusGain = shouldResume;
            controller.pause();
        } else if (change == AudioManager.AUDIOFOCUS_GAIN && resumeOnFocusGain) {
            resumeOnFocusGain = false;
            userPaused = false;
            controller.play();
        }
    };

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                userPaused = true;
                resumeOnFocusGain = false;
                controller.pause();
            }
        }
    };

    private final BroadcastReceiver accompanimentReady = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String trackId = intent.getStringExtra(AccompanimentJobs.TRACK_ID);
            if (trackId != null && controller != null) {
                controller.attachAccompaniment(trackId, LibraryRepository.accompanimentFile(context, trackId));
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        LocaleUtil.init(this);
        controller = new PlaybackController(this, this);
        registerAccompanimentReceiver();
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createNotificationChannel();
        createMediaSession();
        playbackEndMode = PlaybackEndMode.load(this);
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                getPackageName() + ":playback");
        wakeLock.setReferenceCounted(false);
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerAccompanimentReceiver() {
        IntentFilter ready = new IntentFilter(AccompanimentJobs.READY);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(accompanimentReady, ready, AccompanimentJobs.permission(this), null,
                    Context.RECEIVER_NOT_EXPORTED);
        } else {
            // Earlier Android releases use the signature permission to restrict senders.
            registerReceiver(accompanimentReady, ready, AccompanimentJobs.permission(this), null);
        }
    }

    public PlaybackService getService() {
        return this;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
        if (listener != null && snapshot != null) listener.onState(snapshot);
    }

    public void clearListener(Listener listener) {
        if (this.listener == listener) this.listener = null;
    }

    public PlaybackController.StateSnapshot getState() {
        return snapshot;
    }

    public void setSilent(boolean silent) {
        this.silent = silent;
        controller.setSilent(silent);
    }

    public void load(File file) {
        handledCompletion = false;
        controller.load(file);
    }

    public void load(File file, String trackId, File accompaniment) {
        handledCompletion = false;
        controller.load(file, trackId, accompaniment);
    }

    public void setCanSkipTracks(boolean canSkipTracks) {
        if (this.canSkipTracks == canSkipTracks) return;
        this.canSkipTracks = canSkipTracks;
        if (snapshot != null) {
            updateMediaSession(snapshot);
            if (foreground) showForegroundNotification();
        }
    }

    public void setPlaybackEndMode(PlaybackEndMode mode) {
        PlaybackEndMode next = mode == null ? PlaybackEndMode.STOP : mode;
        if (this.playbackEndMode == next) return;
        this.playbackEndMode = next;
        PlaybackEndMode.save(this, next);
    }

    public PlaybackEndMode getPlaybackEndMode() {
        return playbackEndMode;
    }

    public void unload() {
        controller.unload();
        abandonAudioFocus();
    }

    public void toggleAccompaniment(String trackId) {
        controller.toggleAccompaniment(trackId);
    }

    public void setAccompanimentMix(String trackId, float mix) {
        controller.setAccompanimentMix(trackId, mix);
    }

    public void setVocalSolo(String trackId, boolean enabled) {
        controller.setVocalSolo(trackId, enabled);
    }

    public void attachAccompaniment(String trackId, File file) {
        controller.attachAccompaniment(trackId, file);
    }

    public void setTrackMetadata(String title, String artist) {
        String cleanTitle = title == null || title.isBlank() ? null : title.trim();
        String cleanArtist = artist == null || artist.isBlank() ? null : artist.trim();
        if (Objects.equals(trackTitle, cleanTitle) && Objects.equals(trackArtist, cleanArtist)) return;
        trackTitle = cleanTitle;
        trackArtist = cleanArtist;
        metadataDurationFrames = -1;
        if (snapshot != null) {
            updateMediaMetadata(snapshot);
            if (foreground) showForegroundNotification();
        }
    }

    public void afterPendingCommands(Runnable callback) { controller.afterPendingCommands(callback); }

    public void play() {
        if (!requestAudioFocus()) {
            notifyError(LocaleUtil.localized(this).getString(R.string.msg_audio_focus_lost));
            return;
        }
        userPaused = false;
        resumeOnFocusGain = false;
        controller.play();
    }

    public void pause() {
        userPaused = true;
        resumeOnFocusGain = false;
        controller.pause();
    }

    public void togglePlayPause() {
        if (snapshot != null && snapshot.isPlayingIntent()) pause();
        else play();
    }

    public void stop() {
        userPaused = true;
        resumeOnFocusGain = false;
        controller.stop();
        abandonAudioFocus();
    }

    public void seekToFrame(long frame) {
        controller.seekToFrame(frame);
    }

    public void seekBySeconds(double seconds) {
        controller.seekBySeconds(seconds);
    }

    public void setParameters(double semitones, double speed) {
        controller.setParameters(semitones, speed);
    }

    public void setLoop(long aFrame, long bFrame, double leadSeconds,
                        double gapSeconds, int rounds) {
        controller.setLoop(aFrame, bFrame, leadSeconds, gapSeconds, rounds);
    }

    public void clearLoop() {
        controller.clearLoop();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_PLAY.equals(action)) play();
        else if (ACTION_PAUSE.equals(action)) pause();
        else if (ACTION_TOGGLE.equals(action)) togglePlayPause();
        else if (ACTION_PREV.equals(action)) {
            if (listener != null) listener.onSkipTrack(-1);
        } else if (ACTION_NEXT.equals(action)) {
            if (listener != null) listener.onSkipTrack(1);
        } else if (ACTION_STOP.equals(action)) {
            stop();
            hideForegroundNotification();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override public void onState(PlaybackController.StateSnapshot state) {
        snapshot = state;
        boolean playing = state.isPlayingIntent();
        if (playing || state.state == PlaybackController.State.COMPLETE ||
                state.state == PlaybackController.State.PAUSED) {
            showForegroundNotification();
        } else {
            hideForegroundNotification();
        }
        if (playing) {
            if (!wakeLock.isHeld()) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
            registerNoisyReceiver();
        } else {
            if (wakeLock.isHeld()) wakeLock.release();
            unregisterNoisyReceiver();
        }
        updateMediaSession(state);
        updateMediaMetadata(state);
        if (listener != null) listener.onState(state);
        handleTrackCompletionIfNeeded(state);
    }

    private void handleTrackCompletionIfNeeded(PlaybackController.StateSnapshot state) {
        if (state.state != PlaybackController.State.COMPLETE) {
            handledCompletion = false;
            completedTrackId = state.trackId;
            return;
        }
        if (handledCompletion && Objects.equals(completedTrackId, state.trackId)) {
            return;
        }
        handledCompletion = true;
        completedTrackId = state.trackId;
        if (playbackEndMode == PlaybackEndMode.REPEAT_ONE) {
            seekToFrame(0);
            play();
        } else if (playbackEndMode == PlaybackEndMode.SEQUENCE) {
            if (listener != null) listener.onTrackCompleted();
        }
    }

    @Override public void onError(String message) {
        if (listener != null) listener.onError(message);
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        if (snapshot == null || !snapshot.isPlayingIntent()) {
            hideForegroundNotification();
            stopSelf();
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        unregisterNoisyReceiver();
        unregisterReceiver(accompanimentReady);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        abandonAudioFocus();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
        }
        if (controller != null) controller.close();
        hideForegroundNotification();
        super.onDestroy();
    }

    private void createMediaSession() {
        mediaSession = new MediaSession(this, "KareokePlayback");
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS |
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        updateMediaMetadata(snapshot);
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { PlaybackService.this.play(); }
            @Override public void onPause() { PlaybackService.this.pause(); }
            @Override public void onStop() { PlaybackService.this.stop(); }
            @Override public void onSkipToPrevious() {
                if (listener != null) listener.onSkipTrack(-1);
            }
            @Override public void onSkipToNext() {
                if (listener != null) listener.onSkipTrack(1);
            }
            @Override public void onSeekTo(long positionMs) {
                if (snapshot != null && snapshot.sampleRate > 0)
                    seekToFrame(positionMs * snapshot.sampleRate / 1000);
            }
        });
        mediaSession.setActive(true);
    }

    private void updateMediaSession(PlaybackController.StateSnapshot state) {
        int mediaState;
        if (state.state == PlaybackController.State.PLAYING)
            mediaState = PlaybackState.STATE_PLAYING;
        else if (state.state == PlaybackController.State.WAITING)
            mediaState = PlaybackState.STATE_BUFFERING;
        else if (state.state == PlaybackController.State.PAUSED)
            mediaState = PlaybackState.STATE_PAUSED;
        else if (state.state == PlaybackController.State.COMPLETE)
            mediaState = PlaybackState.STATE_STOPPED;
        else if (state.state == PlaybackController.State.ERROR)
            mediaState = PlaybackState.STATE_ERROR;
        else mediaState = PlaybackState.STATE_NONE;
        long positionMs = state.sampleRate > 0
                ? state.positionFrames * 1000 / state.sampleRate : 0;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE |
                PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP |
                PlaybackState.ACTION_SEEK_TO;
        if (canSkipTracks) {
            actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SKIP_TO_NEXT;
        }
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(mediaState, positionMs, (float) state.speed)
                .build());
    }

    private void updateMediaMetadata(PlaybackController.StateSnapshot state) {
        long durationFrames = state == null ? 0 : state.durationFrames;
        String currentId = state == null ? null : state.trackId;
        if (durationFrames == metadataDurationFrames && Objects.equals(currentId, metadataTrackId)) return;
        metadataDurationFrames = durationFrames;
        metadataTrackId = currentId;
        long durationMs = state != null && state.sampleRate > 0
                ? durationFrames * 1000 / state.sampleRate : 0;
        Context lctx = LocaleUtil.localized(this);
        String resolvedTitle = trackTitle != null ? trackTitle : lctx.getString(R.string.app_display_name);
        String resolvedArtist = trackArtist != null ? trackArtist : lctx.getString(R.string.playback_artist_label);
        mediaSession.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, resolvedTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, resolvedArtist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build());
    }

    private void createNotificationChannel() {
        Context lctx = LocaleUtil.localized(this);
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                lctx.getString(R.string.playback_channel_name), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(lctx.getString(R.string.playback_channel_desc));
        channel.setShowBadge(false);
        notificationManager.createNotificationChannel(channel);
    }

    private void showForegroundNotification() {
        Context lctx = LocaleUtil.localized(this);
        boolean playing = snapshot != null && snapshot.isPlayingIntent();
        String title = trackTitle != null ? trackTitle : lctx.getString(R.string.app_display_name);
        String text = snapshot == null ? lctx.getString(R.string.notify_audio_ready) : snapshot.message;
        if (foreground && playing == lastNotifyPlaying
                && canSkipTracks == lastNotifyCanSkip
                && Objects.equals(title, lastNotifyTitle)
                && Objects.equals(text, lastNotifyText)) {
            return;
        }
        Intent activity = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, activity,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action playPause = new Notification.Action.Builder(
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                lctx.getString(playing ? R.string.notify_pause : R.string.notify_play),
                servicePendingIntent(playing ? ACTION_PAUSE : ACTION_PLAY, 1))
                .build();
        Notification.Action stop = new Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel, lctx.getString(R.string.notify_stop),
                servicePendingIntent(ACTION_STOP, 2)).build();
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(contentIntent)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setOnlyAlertOnce(true);
        List<Integer> compact = new ArrayList<>();
        if (canSkipTracks) {
            Notification.Action prev = new Notification.Action.Builder(
                    android.R.drawable.ic_media_previous,
                    lctx.getString(R.string.cd_prev_track),
                    servicePendingIntent(ACTION_PREV, 3)).build();
            Notification.Action next = new Notification.Action.Builder(
                    android.R.drawable.ic_media_next,
                    lctx.getString(R.string.cd_next_track),
                    servicePendingIntent(ACTION_NEXT, 4)).build();
            builder.addAction(prev);
            builder.addAction(playPause);
            builder.addAction(next);
            builder.addAction(stop);
            compact.add(0);
            compact.add(1);
            compact.add(2);
        } else {
            builder.addAction(playPause);
            builder.addAction(stop);
            compact.add(0);
            compact.add(1);
        }
        int[] compactIndices = new int[compact.size()];
        for (int i = 0; i < compact.size(); i++) compactIndices[i] = compact.get(i);
        Notification notification = builder
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(compactIndices))
                .build();
        if (!foreground) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, notification);
                }
                foreground = true;
                lastNotifyPlaying = playing;
                lastNotifyCanSkip = canSkipTracks;
                lastNotifyTitle = title;
                lastNotifyText = text;
            } catch (RuntimeException restricted) {
                Log.w("KareokePlayback", "foreground start restricted", restricted);
            }
        } else {
            notificationManager.notify(NOTIFICATION_ID, notification);
            lastNotifyPlaying = playing;
            lastNotifyCanSkip = canSkipTracks;
            lastNotifyTitle = title;
            lastNotifyText = text;
        }
    }

    private void hideForegroundNotification() {
        lastNotifyTitle = null;
        lastNotifyText = null;
        if (!foreground) return;
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
    }

    private PendingIntent servicePendingIntent(String action, int requestCode) {
        Intent intent = new Intent(this, PlaybackService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private boolean requestAudioFocus() {
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(focusChangeListener, new Handler(Looper.getMainLooper()))
                    .build();
        }
        return audioManager.requestAudioFocus(focusRequest) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonAudioFocus() {
        if (focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
    }

    private void registerNoisyReceiver() {
        if (noisyRegistered) return;
        ContextCompat.registerReceiver(this, noisyReceiver,
                new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        noisyRegistered = true;
    }

    private void unregisterNoisyReceiver() {
        if (!noisyRegistered) return;
        unregisterReceiver(noisyReceiver);
        noisyRegistered = false;
    }

    private void notifyError(String message) {
        if (listener != null) listener.onError(message);
    }
}

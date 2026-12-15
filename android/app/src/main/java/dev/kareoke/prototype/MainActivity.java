package dev.kareoke.prototype;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.library.FloatingNavBar;
import dev.kareoke.prototype.ui.library.LibraryViewController;
import dev.kareoke.prototype.ui.library.MiniPlayerBar;
import dev.kareoke.prototype.ui.practice.PracticeViewController;
import dev.kareoke.prototype.ui.practice.RomajiTextHelper;
import dev.kareoke.prototype.ui.practice.VocalMixHelper;
import dev.kareoke.prototype.ui.settings.SettingsViewController;
import dev.kareoke.prototype.ui.sheets.ActionSheetHelper;
import dev.kareoke.prototype.ui.sheets.LoopControlSheet;
import dev.kareoke.prototype.ui.sheets.LyricsOffsetSheet;
import dev.kareoke.prototype.ui.sheets.PitchSpeedSheet;
import dev.kareoke.prototype.ui.sheets.TransferSheet;
import dev.kareoke.prototype.ui.sheets.VocalMixSheet;
import java.io.File;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends AppCompatActivity implements PlaybackService.Listener {
    private static final int SELECT_FLAC = 1;
    private static final int SELECT_LYRICS = 2;
    private static final int SELECT_ACCOMPANIMENT = 3;

    private static final String ACTION_TEST_SYNTHETIC = "dev.kareoke.prototype.TEST_SYNTHETIC";
    private static final String ACTION_TEST_TRACK = "dev.kareoke.prototype.TEST_TRACK";
    private static final String ACTION_TEST_CONTROLS = "dev.kareoke.prototype.TEST_CONTROLS";
    private static final String ACTION_TEST_SEEK_OUTSIDE = "dev.kareoke.prototype.TEST_SEEK_OUTSIDE";
    private static final String ACTION_TEST_RAPID_LOOP = "dev.kareoke.prototype.TEST_RAPID_LOOP";
    private static final String ACTION_TEST_FULL_RENDER = "dev.kareoke.prototype.TEST_FULL_RENDER";
    private static final String ACTION_TEST_LIBRARY_DEDUPE = "dev.kareoke.prototype.TEST_LIBRARY_DEDUPE";
    private static final String ACTION_TEST_IMPORT_STAGED = "dev.kareoke.prototype.TEST_IMPORT_STAGED";
    private static final String ACTION_TEST_RENAME_CURRENT = "dev.kareoke.prototype.TEST_RENAME_CURRENT";
    private static final String ACTION_TEST_IMPORT_LYRICS_STAGED = "dev.kareoke.prototype.TEST_IMPORT_LYRICS_STAGED";
    private static final String ACTION_TEST_PLAYBACK_PARAMS = "dev.kareoke.prototype.TEST_PLAYBACK_PARAMS";

    private static final String STATE_SETTINGS_OPEN = "settings_open";
    private static final String STATE_PRACTICE_OPEN = "practice_open";
    private static final String PREF_HALF_MIC_VOCAL_PERCENT = "preferred_half_mic_vocal_percent";

    private final ExecutorService renderTester = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private PlaybackService controller;
    private LibraryRepository library;
    private TrackEntity currentTrackEntity;
    private PracticeStateEntity currentPracticeState;
    private PlaybackController.StateSnapshot snapshot;
    private LyricsEntity currentLyrics;
    private TrackEntity pendingLyricsTargetTrack;
    private TrackEntity pendingAccompanimentTargetTrack;
    private long lyricsLoadGeneration = 0L;
    private final Queue<Uri> pendingImportQueue = new ArrayDeque<>();

    private AppTheme appTheme;
    private ThemePalette.NightMode nightMode;
    private ThemePalette palette;

    private FrameLayout rootFrame;
    private FrameLayout tabHost;
    private LinearLayout bottomOverlay;
    private LibraryViewController libraryView;
    private SettingsViewController settingsView;
    private BottomSheetDialog pairingDialog;
    private PracticeViewController practiceView;
    private MiniPlayerBar miniPlayer;
    private FloatingNavBar floatingNav;
    private TextView globalStatusPill;
    private int currentTab = 0;

    private PitchSpeedSheet activePitchSpeedSheet;
    private VocalMixSheet activeVocalMixSheet;
    private LoopControlSheet activeLoopSheet;
    private TransferSheet activeTransferSheet;
    private BottomSheetDialog activeUpdateDialog;
    private PlaybackEndMode playbackEndMode = PlaybackEndMode.STOP;
    private AtomicBoolean activeModelDownloadCancel;
    private boolean modelDownloadInFlight = false;
    private boolean accompanimentReceiverRegistered = false;

    private File track;
    private int currentPitch = 0;
    private double currentSpeed = 1.0;
    private float currentAccompanimentMix = 0.0f;
    private boolean currentVocalSolo = false;
    private int preferredHalfMicVocalPercent = VocalMixHelper.DEFAULT_HALF_MIC_VOCAL_PERCENT;
    private double currentLeadSec = 1.0;
    private double currentGapSec = 0.0;
    private int currentTargetRounds = 0;
    private long loopA = -1;
    private long loopB = -1;
    private long lastStatePersistedAt = 0L;
    private boolean restoringTrack = false;
    private long restoreGeneration = 0L;
    private boolean bound = false;
    private boolean libraryReady = false;
    private boolean incomingIntentHandled = false;
    private boolean playbackInitialized = false;
    private boolean persistPlayback = false;
    private boolean resumed = false;
    private int accompanimentRefreshGeneration = 0;
    private int activeTrackGeneratingPercent = -1;
    private final Runnable hideGlobalStatusPill = () -> {
        if (globalStatusPill == null) return;
        globalStatusPill.animate().alpha(0f).setDuration(220)
                .withEndAction(() -> globalStatusPill.setVisibility(View.GONE)).start();
    };
    private final BroadcastReceiver accompanimentReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (isDestroyed() || intent == null) return;
            String action = intent.getAction();
            String trackId = intent.getStringExtra(AccompanimentJobs.TRACK_ID);
            if (AccompanimentJobs.READY.equals(action)) {
                if (currentTrackEntity != null && currentTrackEntity.id.equals(trackId)) {
                    activeTrackGeneratingPercent = -1;
                }
                refreshLibrary();
                refreshStorageSummary();
                updateAccompanimentRefresh();
            } else if (AccompanimentJobs.FAILED.equals(action)) {
                if (currentTrackEntity != null && currentTrackEntity.id.equals(trackId)) {
                    activeTrackGeneratingPercent = -1;
                }
                refreshLibrary();
                updateAccompanimentRefresh();
                showStatus(getString(R.string.msg_accomp_failed_general));
            }
        }
    };
    private final Runnable refreshAccompaniment = this::refreshAccompanimentOverview;
    private final Runnable refreshAfterSync = () -> {
        if (isDestroyed()) return;
        refreshLibrary();
        refreshStorageSummary();
        loadLyricsForTrack();
    };

    private final AutoLyricsCoordinator.Listener autoLyricsListener = (trackId, lyricsAdded, romajiAdded) -> {
        if (isDestroyed()) return;
        refreshLibrary();
        if (currentTrackEntity != null && trackId.equals(currentTrackEntity.id)) {
            loadLyricsForTrack();
        }
    };

    private final Runnable peerLibraryChanged = () -> {
        main.removeCallbacks(refreshAfterSync);
        main.postDelayed(refreshAfterSync, 200);
    };
    private final androidx.activity.result.ActivityResultLauncher<Intent> pairingScanner =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    DevicePairing.start(this, result.getData().getStringExtra(PairingScannerActivity.EXTRA_RESULT));
                }
                if (currentTab == 1) showDevicePairing();
            });

    private void showDevicePairing() {
        if (pairingDialog != null && pairingDialog.isShowing()) return;
        pairingDialog = DevicePairingDialog.show(this, palette, () -> {
            pairingDialog.dismiss();
            pairingScanner.launch(new Intent(this, PairingScannerActivity.class));
        });
    }

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            PlaybackService.LocalBinder binder = (PlaybackService.LocalBinder) service;
            controller = binder.getService();
            bound = true;
            controller.setListener(MainActivity.this);
            controller.setPlaybackEndMode(playbackEndMode);
            if (libraryView != null) controller.setCanSkipTracks(libraryView.canSkipTracks());
            if (currentTrackEntity != null) {
                controller.setTrackMetadata(currentTrackEntity.title, currentTrackEntity.artist);
            }
            maybeInitializePlayback();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            bound = false;
            controller = null;
        }
    };

    @Override public void onCreate(Bundle state) {
        LocaleUtil.init(this);
        playbackEndMode = PlaybackEndMode.load(this);
        appTheme = AppTheme.fromPreference(getPreferences(MODE_PRIVATE)
                .getString(AppTheme.PREFERENCE_KEY, null));
        nightMode = ThemePalette.NightMode.fromPreference(getPreferences(MODE_PRIVATE)
                .getString(ThemePalette.NightMode.PREFERENCE_KEY, null));
        preferredHalfMicVocalPercent = VocalMixHelper.clampHalfMicPercent(
                getPreferences(MODE_PRIVATE).getInt(
                        PREF_HALF_MIC_VOCAL_PERCENT, VocalMixHelper.DEFAULT_HALF_MIC_VOCAL_PERCENT));
        AppCompatDelegate.setDefaultNightMode(toAppCompatNightMode(nightMode));
        super.onCreate(state);

        buildUi();
        applyCurrentTheme();

        if (state != null) {
            if (state.getBoolean(STATE_SETTINGS_OPEN)) {
                selectTab(1, false);
            }
            if (state.getBoolean(STATE_PRACTICE_OPEN)) {
                practiceView.show(false);
            }
        }

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (practiceView.isVisible()) {
                    practiceView.hide(true);
                    updateKeepScreenOn();
                    refreshLibrary();
                } else if (currentTab == 1) {
                    selectTab(0, true);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });

        library = new LibraryRepository(this);
        DevicePairing.observeLibrary(peerLibraryChanged);
        AutoLyricsCoordinator.get(this).addListener(autoLyricsListener);
        registerAccompanimentReceiver();
        runStartupModelMigration();
        if (currentTab == 1) refreshStorageSummary();
        loadLibrary();
        AccompanimentJobs.request(this);
        Intent serviceIntent = new Intent(this, PlaybackService.class);
        startService(serviceIntent);
        bound = bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);
        requestNotificationPermission();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(STATE_SETTINGS_OPEN, currentTab == 1);
        state.putBoolean(STATE_PRACTICE_OPEN, practiceView != null && practiceView.isVisible());
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (nightMode == ThemePalette.NightMode.SYSTEM) {
            applyCurrentTheme();
        }
    }

    private void buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(rootFrame);

        tabHost = new FrameLayout(this);
        rootFrame.addView(tabHost, new FrameLayout.LayoutParams(-1, -1));

        libraryView = new LibraryViewController(this, new LibraryViewController.Listener() {
            @Override public void onTrackSelected(TrackEntity selected) {
                if (currentTrackEntity != null && selected.id.equals(currentTrackEntity.id)) {
                    if (snapshot == null || !snapshot.isPlayingIntent()) {
                        replayCurrent();
                    }
                    openPractice();
                    return;
                }
                persistCurrentState();
                library.selectTrack(selected.id, new LibraryRepository.Callback<>() {
                    @Override public void onResult(LibraryRepository.CurrentTrack loaded) {
                        loadCurrentInController(loaded, true, true, true);
                        openPractice();
                    }

                    @Override public void onError(String message) {
                        showError(getString(R.string.err_switch_track, message));
                    }
                });
            }

            @Override public void onTrackMore(TrackEntity target) {
                openTrackMenu(target);
            }

            @Override public void onImportRequested() { showImportMenu(); }
            @Override public void onImportMacRequested() { showDevicePairing(); }
            @Override public void onImportPhoneRequested() { chooseFile(); }
        });
        tabHost.addView(libraryView.getView(), new FrameLayout.LayoutParams(-1, -1));

        settingsView = new SettingsViewController(this, appTheme, nightMode,
                new SettingsViewController.Listener() {
                    @Override public void onLanguageSelected(boolean english) {
                        AppCompatDelegate.setApplicationLocales(
                                androidx.core.os.LocaleListCompat.forLanguageTags(english ? "en" : "zh-CN"));
                    }
                    @Override public void onThemeSelected(AppTheme theme) {
                        appTheme = theme;
                        getPreferences(MODE_PRIVATE).edit()
                                .putString(AppTheme.PREFERENCE_KEY, theme.key).apply();
                        applyCurrentTheme();
                    }

                    @Override public void onNightModeSelected(ThemePalette.NightMode mode) {
                        nightMode = mode;
                        getPreferences(MODE_PRIVATE).edit()
                                .putString(ThemePalette.NightMode.PREFERENCE_KEY, mode.key).apply();
                        AppCompatDelegate.setDefaultNightMode(toAppCompatNightMode(mode));
                        applyCurrentTheme();
                    }

                    @Override public void onAutoAccompanimentChanged(boolean enabled) {
                        updateAccompanimentRefresh();
                    }

                    @Override public void onDevicePairing() { showDevicePairing(); }

                    @Override public void onDownloadModelRequested() { startModelDownload(); }

                    @Override public void onCancelModelDownloadRequested() { cancelModelDownload(); }

                    @Override public void onDeleteModelRequested() { confirmDeleteModel(); }

                    @Override public void onRequireModelBeforeAutoAccompaniment() {
                        showStatus(getString(R.string.msg_download_model_first));
                        settingsView.scrollToAccompanimentCard();
                    }

                    @Override public void onCheckUpdates() {
                        if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) {
                            activeUpdateDialog.dismiss();
                        }
                        activeUpdateDialog = UpdateDialog.show(MainActivity.this, palette);
                    }
                });
        settingsView.getView().setVisibility(View.GONE);
        tabHost.addView(settingsView.getView(), new FrameLayout.LayoutParams(-1, -1));

        // Floating top status pill for Library / Settings tabs
        globalStatusPill = new TextView(this);
        globalStatusPill.setTextSize(13f);
        globalStatusPill.setGravity(Gravity.CENTER);
        globalStatusPill.setPadding(UiUtil.dp(this, 16), UiUtil.dp(this, 10),
                UiUtil.dp(this, 16), UiUtil.dp(this, 10));
        globalStatusPill.setElevation(UiUtil.dpf(this, 6f));
        globalStatusPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        statusLp.topMargin = UiUtil.dp(this, 16);
        statusLp.setMarginStart(UiUtil.dp(this, 24));
        statusLp.setMarginEnd(UiUtil.dp(this, 24));
        rootFrame.addView(globalStatusPill, statusLp);

        // Floating bottom overlay (MiniPlayerBar + FloatingNavBar)
        bottomOverlay = new LinearLayout(this);
        bottomOverlay.setOrientation(LinearLayout.VERTICAL);
        bottomOverlay.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomOverlay.setClipChildren(false);
        bottomOverlay.setClipToPadding(false);
        bottomOverlay.setPadding(UiUtil.dp(this, 16), UiUtil.dp(this, 6),
                UiUtil.dp(this, 16), UiUtil.dp(this, 12));

        miniPlayer = new MiniPlayerBar(this, new MiniPlayerBar.Listener() {
            @Override public void onExpandPractice() { openPractice(); }
            @Override public void onTogglePlayPause() { togglePlayPause(); }
        });
        LinearLayout.LayoutParams miniLp = new LinearLayout.LayoutParams(-1, -2);
        miniLp.bottomMargin = UiUtil.dp(this, 10);
        bottomOverlay.addView(miniPlayer.getView(), miniLp);

        floatingNav = new FloatingNavBar(this, index -> selectTab(index, true));
        bottomOverlay.addView(floatingNav.getView(), new LinearLayout.LayoutParams(
                UiUtil.dp(this, 244), UiUtil.dp(this, 56)));

        rootFrame.addView(bottomOverlay, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        // Full-screen Practice overlay
        practiceView = new PracticeViewController(this, new PracticeViewController.Listener() {
            @Override public void onCollapseRequested() {
                practiceView.hide(true);
                updateKeepScreenOn();
                refreshLibrary();
            }

            @Override public void onMoreMenuRequested() { showCurrentTrackMenu(); }

            @Override public void onToggleRomaji() {
                boolean shown = getPreferences(MODE_PRIVATE).getBoolean("show_romaji", true);
                boolean next = !shown;
                getPreferences(MODE_PRIVATE).edit().putBoolean("show_romaji", next).apply();
                practiceView.updateRomajiToggle(next);
            }

            @Override public void onImportLyricsRequested() {
                if (currentTrackEntity != null) chooseLyrics(currentTrackEntity);
            }

            @Override public void onSeekToFrame(long frame) {
                if (controller != null) controller.seekToFrame(frame);
            }

            @Override public void onPrevTrackRequested() { skipTrack(-1); }
            @Override public void onNextTrackRequested() { skipTrack(1); }
            @Override public void onCyclePlaybackEndMode() { cyclePlaybackEndMode(); }
            @Override public void onReplayRequested() { replayCurrent(); }
            @Override public void onPlayPauseRequested() { togglePlayPause(); }

            @Override public void onLoopButtonClicked() {
                if (snapshot == null) return;
                if (snapshot.loopEnabled) {
                    controller.clearLoop();
                    practiceView.showToastPill(getString(R.string.msg_loop_exited), false);
                } else if (hasValidLoopBounds()) {
                    applyLoop();
                } else {
                    showLoopSheet();
                }
            }

            @Override public void onOpenPitchSpeedSheet() { showPitchSpeedSheet(); }
            @Override public void onOpenLoopSheet() { showLoopSheet(); }

            @Override public void onQuickCycleVocalMix() { quickCycleVocalMix(); }
            @Override public void onOpenVocalMixSheet() { showVocalMixSheet(); }

            @Override public void onOpenAccompanimentSettings() {
                navigateToModelDownload();
            }

            @Override public void onApplyLineRangeLoop(long startFrame, long endFrame) {
                if (controller == null) return;
                loopA = startFrame;
                loopB = endFrame;
                practiceView.setLoopBounds(loopA, loopB);
                controller.setLoop(loopA, loopB, currentLeadSec, currentGapSec, currentTargetRounds);
                practiceView.showToastPill(getString(R.string.practice_selection_toast_applied), false);
            }
        });
        practiceView.setPlaybackEndMode(playbackEndMode);
        rootFrame.addView(practiceView.getView(), new FrameLayout.LayoutParams(-1, -1));
    }

    private void applyCurrentTheme() {
        boolean dark = ThemePalette.isDarkActive(this, nightMode);
        palette = ThemePalette.resolve(appTheme, dark);

        getTheme().applyStyle(appTheme.overlay, true);
        getWindow().setStatusBarColor(palette.bg);
        getWindow().setNavigationBarColor(palette.bg);
        updateSystemBarAppearance(!dark);

        rootFrame.setBackgroundColor(palette.bg);
        libraryView.applyTheme(palette);
        settingsView.applyTheme(palette);
        practiceView.applyTheme(palette);
        miniPlayer.applyTheme(palette);
        floatingNav.applyTheme(palette);
        if (globalStatusPill != null) {
            globalStatusPill.setTextColor(palette.ink);
            globalStatusPill.setBackground(UiUtil.roundedStroke(
                    this, palette.surfaceElevated, palette.outlineSubtle, 1f, 18f));
        }
        refreshModelUi();
    }

    private void updateSystemBarAppearance(boolean lightBars) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(lightBars ? mask : 0, mask);
            }
        } else {
            @SuppressWarnings("deprecation")
            int flags = lightBars
                    ? (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
                    : 0;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private static int toAppCompatNightMode(ThemePalette.NightMode mode) {
        switch (mode) {
            case LIGHT: return AppCompatDelegate.MODE_NIGHT_NO;
            case DARK: return AppCompatDelegate.MODE_NIGHT_YES;
            case SYSTEM:
            default: return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        }
    }

    private void selectTab(int index, boolean animate) {
        if (currentTab == index) return;
        currentTab = index;
        floatingNav.select(index, animate);

        View incoming = index == 0 ? libraryView.getView() : settingsView.getView();
        View outgoing = index == 0 ? settingsView.getView() : libraryView.getView();
        incoming.setVisibility(View.VISIBLE);
        if (animate && UiUtil.animationsEnabled()) {
            float offset = UiUtil.dp(this, index == 1 ? 18 : -18);
            incoming.setAlpha(0f);
            incoming.setTranslationX(offset);
            incoming.animate().alpha(1f).translationX(0f).setDuration(200).start();
            outgoing.setVisibility(View.GONE);
            outgoing.setTranslationX(0f);
            outgoing.setAlpha(1f);
        } else {
            outgoing.setVisibility(View.GONE);
        }

        if (index == 0) {
            refreshLibrary();
        } else {
            refreshStorageSummary();
        }
        updateAccompanimentRefresh();
    }

    private void openPractice() {
        if (currentTrackEntity == null) return;
        practiceView.setTrack(currentTrackEntity);
        practiceView.show(true);
        updateKeepScreenOn();
        updateAccompanimentRefresh();
    }

    private void togglePlayPause() {
        if (controller == null) return;
        if (snapshot != null && snapshot.isPlayingIntent()) {
            controller.togglePlayPause();
        } else {
            controller.setParameters(currentPitch, currentSpeed);
            controller.play();
        }
    }

    private void showPitchSpeedSheet() {
        if (snapshot == null || snapshot.durationFrames <= 0) {
            showError(getString(R.string.err_select_song_first));
            return;
        }
        activePitchSpeedSheet = PitchSpeedSheet.show(
                this, palette, currentPitch, currentSpeed,
                snapshot.isPlayingIntent(),
                new PitchSpeedSheet.Listener() {
                    @Override public void onParametersChanged(int semitones, double speed) {
                        currentPitch = semitones;
                        currentSpeed = speed;
                        if (controller != null) {
                            controller.setParameters(currentPitch, currentSpeed);
                        }
                    }

                    @Override public void onTogglePlayPause() {
                        togglePlayPause();
                    }
                });
    }

    private void quickCycleVocalMix() {
        if (controller == null || currentTrackEntity == null || snapshot == null
                || !hasCurrentAccompaniment()) {
            return;
        }
        int[] next = VocalMixHelper.nextCycleState(
                snapshot.vocalPercent(), snapshot.vocalSolo, preferredHalfMicVocalPercent);
        int nextPercent = next[0];
        boolean nextSolo = next[1] != 0;
        applyVocalMix(VocalMixHelper.mixFromVocalPercent(nextPercent), nextSolo, true);
        practiceView.showToastPill(VocalMixHelper.toastLabel(this, nextPercent, nextSolo), false);
    }

    private void showVocalMixSheet() {
        if (currentTrackEntity == null) {
            showError(getString(R.string.err_select_song_first));
            return;
        }
        if (activeVocalMixSheet != null && activeVocalMixSheet.isShowing()) return;
        boolean hasAccomp = hasCurrentAccompaniment();
        boolean modelReady = AccompanimentModelStore.hasReadyModel(this);
        int genPercent = hasAccomp ? -1 : activeTrackGeneratingPercent;
        int initialPercent = hasAccomp && snapshot != null
                ? snapshot.vocalPercent()
                : (hasAccomp ? VocalMixHelper.vocalPercentFromMix(currentAccompanimentMix) : 100);
        boolean initialSolo = hasAccomp && (snapshot != null ? snapshot.vocalSolo : currentVocalSolo);
        activeVocalMixSheet = VocalMixSheet.show(
                this, palette, hasAccomp, modelReady, genPercent,
                initialPercent, preferredHalfMicVocalPercent,
                initialSolo, snapshot != null && snapshot.isPlayingIntent(),
                new VocalMixSheet.Listener() {
                    @Override public void onMixChanged(float accompanimentMix, boolean vocalSolo, boolean commit) {
                        if (!hasCurrentAccompaniment()) return;
                        applyVocalMix(accompanimentMix, vocalSolo, commit);
                    }

                    @Override public void onTogglePlayPause() {
                        togglePlayPause();
                    }

                    @Override public void onGoToModelDownload() {
                        navigateToModelDownload();
                    }

                    @Override public void onGenerateAccompaniment() {
                        requestAccompanimentGeneration(currentTrackEntity);
                    }

                    @Override public void onImportAccompaniment() {
                        chooseAccompaniment(currentTrackEntity);
                    }
                });
    }

    private void applyVocalMix(float mix, boolean vocalSolo, boolean commit) {
        if (controller == null || currentTrackEntity == null) return;
        float clamped = VocalMixHelper.clampMix(mix);
        currentAccompanimentMix = clamped;
        currentVocalSolo = vocalSolo;
        int vocalPercent = VocalMixHelper.vocalPercentFromMix(clamped);
        if (!vocalSolo && vocalPercent > 0 && vocalPercent < 100 && preferredHalfMicVocalPercent != vocalPercent) {
            preferredHalfMicVocalPercent = vocalPercent;
            getPreferences(MODE_PRIVATE).edit()
                    .putInt(PREF_HALF_MIC_VOCAL_PERCENT, vocalPercent).apply();
        }
        controller.setAccompanimentMix(currentTrackEntity.id, clamped);
        controller.setVocalSolo(currentTrackEntity.id, vocalSolo);
        if (commit && persistPlayback && !restoringTrack && snapshot != null) {
            lastStatePersistedAt = SystemClock.elapsedRealtime();
            library.savePracticeState(currentTrackEntity, snapshot.positionFrames,
                    currentPitch, currentSpeed, snapshot.loopEnabled,
                    loopA, loopB, snapshot.leadFrames, snapshot.gapMs,
                    snapshot.targetRounds, clamped, vocalSolo);
        }
    }

    private void showLoopSheet() {
        if (snapshot == null || snapshot.durationFrames <= 0) {
            showError(getString(R.string.err_select_song_first));
            return;
        }
        if (activeLoopSheet != null && activeLoopSheet.isShowing()) return;
        activeLoopSheet = LoopControlSheet.show(this, palette,
                snapshot.durationFrames, snapshot.sampleRate,
                () -> snapshot == null ? 0L : snapshot.positionFrames,
                loopA, loopB, snapshot.loopEnabled, snapshot.isPlayingIntent(),
                currentLeadSec, currentGapSec, currentTargetRounds,
                new LoopControlSheet.Listener() {
                    @Override public void onTogglePlayPause() {
                        togglePlayPause();
                    }
                    @Override public void onMarkersUpdated(long newA, long newB, boolean keepLoopRunning) {
                        loopA = newA;
                        loopB = newB;
                        practiceView.setLoopBounds(loopA, loopB);
                        if (!keepLoopRunning && snapshot != null && snapshot.loopEnabled && controller != null) {
                            controller.clearLoop();
                        }
                        persistCurrentState();
                    }

                    @Override public void onLoopCurrentLyric() {
                        useSelectedLyricAsLoop();
                    }

                    @Override public void onPickLyricsRange() {
                        int idx = practiceView.getCurrentOrBestLyricIndex();
                        practiceView.enterSelectionFromCurrentOrIndex(idx);
                    }

                    @Override public void onApplyLoop(long a, long b, double leadSec, double gapSec, int rounds) {
                        loopA = a;
                        loopB = b;
                        currentLeadSec = leadSec;
                        currentGapSec = gapSec;
                        currentTargetRounds = rounds;
                        practiceView.setLoopBounds(loopA, loopB);
                        if (controller != null) {
                            controller.setLoop(loopA, loopB, leadSec, gapSec, rounds);
                        }
                    }

                    @Override public void onExitLoop() {
                        if (controller != null) controller.clearLoop();
                    }

                    @Override public void onPrepChanged(double leadSec, double gapSec, int rounds) {
                        currentLeadSec = leadSec;
                        currentGapSec = gapSec;
                        currentTargetRounds = rounds;
                        persistCurrentState();
                    }
                });
    }

    private void showOffsetSheet() {
        if (currentTrackEntity == null || currentLyrics == null) {
            showError(getString(R.string.err_no_lyrics_yet));
            return;
        }
        LyricsOffsetSheet.show(this, palette, currentLyrics.offsetMs, deltaMs ->
                library.adjustLyricsOffset(currentTrackEntity, deltaMs, new LibraryRepository.Callback<>() {
                    @Override public void onResult(LyricsEntity lyrics) {
                        currentLyrics = lyrics;
                        boolean showRomaji = getPreferences(MODE_PRIVATE).getBoolean("show_romaji", true);
                        practiceView.setLyrics(lyrics, showRomaji);
                    }

                    @Override public void onError(String message) {
                        showError(getString(R.string.err_lyrics_offset, message));
                    }
                }));
    }

    private void showImportMenu() {
        ActionSheetHelper.showImportMenu(this, palette, new ActionSheetHelper.ImportChoiceListener() {
            @Override public void onMacSyncImport() { showDevicePairing(); }
            @Override public void onPhoneFileImport() { chooseFile(); }
            @Override public void onBrowserImport() { showTransferSheet(); }
        });
    }

    private void showTransferSheet() {
        if (activeTransferSheet != null && activeTransferSheet.isShowing()) return;
        activeTransferSheet = TransferSheet.show(this, palette, library, this::refreshLibrary);
    }

    private void showCurrentTrackMenu() {
        if (currentTrackEntity == null) {
            showError(getString(R.string.err_select_track_first));
            return;
        }
        openTrackMenu(currentTrackEntity);
    }

    private void openTrackMenu(TrackEntity target) {
        if (target == null || library == null) return;
        boolean isCurrent = currentTrackEntity != null && target.id.equals(currentTrackEntity.id);
        library.resolveTrackMenuState(target.id, new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.TrackMenuState menuState) {
                if (isDestroyed()) return;
                boolean showOffset = isCurrent && (currentLyrics != null || menuState.hasLyrics);
                ActionSheetHelper.showTrackMenu(MainActivity.this, palette, target, showOffset,
                        menuState.hasLyrics, menuState.hasAccompaniment, menuState.fetchMode,
                        new ActionSheetHelper.TrackActionListener() {
                            @Override public void onImportLyrics(TrackEntity t) { chooseLyrics(t); }
                            @Override public void onManualFetch(TrackEntity t) { triggerManualFetch(t); }
                            @Override public void onAdjustLyricsOffset(TrackEntity t) { showOffsetSheet(); }
                            @Override public void onDeleteLyrics(TrackEntity t) { confirmDeleteLyrics(t); }
                            @Override public void onImportAccompaniment(TrackEntity t) { chooseAccompaniment(t); }
                            @Override public void onGenerateAccompaniment(TrackEntity t) { requestAccompanimentGeneration(t); }
                            @Override public void onRenameTrack(TrackEntity t) { showRenameDialog(t); }
                            @Override public void onDeleteTrack(TrackEntity t) { confirmDeleteTrack(t); }
                        });
            }

            @Override public void onError(String message) {
                if (isDestroyed()) return;
                ActionSheetHelper.showTrackMenu(MainActivity.this, palette, target,
                        isCurrent && currentLyrics != null,
                        new ActionSheetHelper.TrackActionListener() {
                            @Override public void onImportLyrics(TrackEntity t) { chooseLyrics(t); }
                            @Override public void onAdjustLyricsOffset(TrackEntity t) { showOffsetSheet(); }
                            @Override public void onDeleteLyrics(TrackEntity t) { confirmDeleteLyrics(t); }
                            @Override public void onImportAccompaniment(TrackEntity t) { chooseAccompaniment(t); }
                            @Override public void onGenerateAccompaniment(TrackEntity t) { requestAccompanimentGeneration(t); }
                            @Override public void onRenameTrack(TrackEntity t) { showRenameDialog(t); }
                            @Override public void onDeleteTrack(TrackEntity t) { confirmDeleteTrack(t); }
                        });
            }
        });
    }

    private void confirmDeleteLyrics(TrackEntity target) {
        if (target == null || library == null) return;
        ActionSheetHelper.showDeleteLyricsConfirmDialog(this, displayLabel(target), () -> {
            library.deleteLyrics(target.id, new LibraryRepository.Callback<>() {
                @Override public void onResult(Boolean deleted) {
                    if (currentTrackEntity != null && target.id.equals(currentTrackEntity.id)) {
                        currentLyrics = null;
                        practiceView.setLyrics(null, false);
                    }
                    refreshLibrary();
                    showStatus(getString(R.string.msg_lyrics_deleted));
                }

                @Override public void onError(String message) {
                    showError(getString(R.string.err_lyrics_delete_failed, message));
                }
            });
        });
    }

    private void chooseAccompaniment(TrackEntity target) {
        if (target == null) return;
        pendingAccompanimentTargetTrack = target;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/flac", "audio/x-flac", "application/octet-stream", "*/*"})
                .addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent, SELECT_ACCOMPANIMENT);
    }

    private void importAccompanimentForTarget(Uri uri, TrackEntity target) {
        if (target == null || library == null) {
            showError(getString(R.string.err_select_song_first));
            return;
        }
        showStatus(getString(R.string.msg_importing_accomp));
        library.importAccompaniment(uri, target, new LibraryRepository.Callback<>() {
            @Override public void onResult(Boolean imported) {
                if (controller != null && currentTrackEntity != null && target.id.equals(currentTrackEntity.id)) {
                    controller.attachAccompaniment(target.id, LibraryRepository.accompanimentFile(MainActivity.this, target.id));
                }
                refreshLibrary();
                refreshStorageSummary();
                updateAccompanimentRefresh();
                showStatus(getString(R.string.msg_accomp_imported));
            }

            @Override public void onError(String message) {
                showError(getString(R.string.err_accomp_import_failed, message));
            }
        });
    }

    private void requestAccompanimentGeneration(TrackEntity target) {
        if (target == null) return;
        if (!AccompanimentModelStore.hasReadyModel(this)) {
            showStatus(getString(R.string.msg_download_model_first));
            if (activeVocalMixSheet != null && activeVocalMixSheet.isShowing()) {
                activeVocalMixSheet.dismiss();
            }
            navigateToModelDownload();
            return;
        }
        AccompanimentJobs.requestTrack(this, target.id);
        showStatus(getString(R.string.msg_accomp_queued, target.title));
        if (currentTrackEntity != null && target.id.equals(currentTrackEntity.id)) {
            activeTrackGeneratingPercent = Math.max(0, activeTrackGeneratingPercent);
        }
        refreshVocalMixSheetState();
        updateAccompanimentRefresh();
    }

    private void triggerManualFetch(TrackEntity target) {
        if (target == null) return;
        showStatus(getString(R.string.msg_auto_fetching));
        AutoLyricsCoordinator.get(this).fetchManual(target.id, outcome -> {
            if (isDestroyed()) return;
            switch (outcome) {
                case LYRICS_AND_ROMAJI_ADDED -> showStatus(getString(R.string.msg_auto_lyrics_and_romaji_found));
                case LYRICS_ADDED -> showStatus(getString(R.string.msg_auto_lyrics_found));
                case ROMAJI_ADDED -> showStatus(getString(R.string.msg_auto_romaji_found));
                case NOT_FOUND_LYRICS -> showStatus(getString(R.string.msg_auto_lyrics_not_found));
                case NOT_FOUND_ROMAJI -> showStatus(getString(R.string.msg_auto_romaji_not_found));
                case NETWORK_ERROR -> showStatus(getString(R.string.msg_auto_fetch_network_error));
                case ALREADY_COMPLETE -> {}
            }
        });
    }

    private void showRenameDialog(TrackEntity target) {
        if (target == null) return;
        ActionSheetHelper.showRenameDialog(this, palette, target,
                (newTitle, newArtist) -> renameTrackFields(target, newTitle, newArtist));
    }

    private void confirmDeleteTrack(TrackEntity target) {
        if (target == null) return;
        ActionSheetHelper.showDeleteConfirmDialog(this, displayLabel(target), () -> {
            boolean deletingCurrent = currentTrackEntity != null && target.id.equals(currentTrackEntity.id);
            if (deletingCurrent && controller != null) {
                controller.pause();
                persistPlayback = false;
            }
            library.deleteTrack(target.id, new LibraryRepository.Callback<>() {
                @Override public void onResult(LibraryRepository.CurrentTrack next) {
                    if (deletingCurrent) {
                        if (next == null) {
                            currentTrackEntity = null;
                            currentLyrics = null;
                            if (controller != null) controller.unload();
                            practiceView.hide(true);
                            updateKeepScreenOn();
                            miniPlayer.update(null, null);
                            showStatus(getString(R.string.track_empty_deleted));
                        } else {
                            loadCurrentInController(next, true);
                        }
                    } else {
                        showStatus(getString(R.string.track_deleted_status, target.title));
                    }
                    refreshLibrary();
                }

                @Override public void onError(String message) {
                    showError(getString(R.string.err_delete_track, message));
                }
            });
        });
    }

    private void maybeInitializePlayback() {
        if (playbackInitialized || controller == null || !libraryReady) return;
        playbackInitialized = true;
        PlaybackController.StateSnapshot existing = controller.getState();
        if (existing != null && existing.durationFrames > 0 && getAction().isEmpty()) {
            persistPlayback = true;
            onState(existing);
            loadLyricsForTrack();
            return;
        }
        if (isDebugTestAction(ACTION_TEST_IMPORT_LYRICS_STAGED)) {
            importStagedLyrics();
        } else if (isDebugTestAction(ACTION_TEST_RENAME_CURRENT) && currentTrackEntity != null) {
            renameTrack(currentTrackEntity, getIntent().getStringExtra("displayName"));
        } else if (isDebugTestAction(ACTION_TEST_IMPORT_STAGED)) {
            importStagedLibrary();
        } else if (isDebugTestAction(ACTION_TEST_PLAYBACK_PARAMS) && currentTrackEntity != null) {
            persistPlayback = false;
            loadCurrentInController(new LibraryRepository.CurrentTrack(
                    currentTrackEntity, currentPracticeState), false);
            runPlaybackParameterTest(
                    getIntent().getFloatExtra("pitch", 0),
                    getIntent().getFloatExtra("speed", 1),
                    getIntent().getIntExtra("seconds", 8));
        } else if (isDebugTestAction(ACTION_TEST_LIBRARY_DEDUPE) && track != null) {
            importAudioUri(Uri.fromFile(track));
        } else if (isDebugTestAction(ACTION_TEST_SYNTHETIC)) {
            persistPlayback = false;
            track = new File(getFilesDir(), "synthetic-test.flac");
            controller.setSilent(true);
            controller.load(track);
            controller.setParameters(getIntent().getFloatExtra("pitch", 4.0f),
                    getIntent().getFloatExtra("speed", 1.0f));
            controller.play();
        } else if (isDebugTestAction(ACTION_TEST_CONTROLS)) {
            persistPlayback = false;
            track = new File(getFilesDir(), "synthetic-test.flac");
            controller.setSilent(true);
            controller.load(track);
            controller.setParameters(-2, 0.85);
            controller.play();
            main.postDelayed(controller::pause, 700);
            main.postDelayed(controller::play, 1000);
            main.postDelayed(() -> controller.setLoop(11_025, 33_075, 0.25, 0.1, 2), 1300);
        } else if (isDebugTestAction(ACTION_TEST_SEEK_OUTSIDE)) {
            persistPlayback = false;
            track = new File(getFilesDir(), "synthetic-test.flac");
            controller.setSilent(true);
            controller.load(track);
            controller.setLoop(11_025, 33_075, 0.25, 0, 0);
            controller.play();
            main.postDelayed(() -> controller.seekToFrame(39_690), 700);
        } else if (isDebugTestAction(ACTION_TEST_RAPID_LOOP) && track != null) {
            persistPlayback = false;
            controller.setSilent(true);
            controller.load(track);
            controller.play();
            main.postDelayed(() -> {
                controller.setLoop(500_000, 1_500_000, 1.0, 0, 0);
                controller.setLoop(600_000, 1_400_000, 0.5, 0.1, 0);
                controller.setLoop(700_000, 1_200_000, 0.25, 0.2, 0);
            }, 1000);
        } else if (isDebugTestAction(ACTION_TEST_FULL_RENDER) && track != null) {
            persistPlayback = false;
            controller.load(track);
            runFullRenderTest(track);
        } else if (track != null) {
            controller.setSilent(isDebugTestAction(ACTION_TEST_TRACK));
            if (isDebugTestAction(ACTION_TEST_TRACK)) {
                persistPlayback = false;
                controller.load(track);
                controller.setParameters(getIntent().getFloatExtra("pitch", 0.0f),
                        getIntent().getFloatExtra("speed", 1.0f));
                controller.play();
                main.postDelayed(controller::pause, 8000);
            } else if (currentTrackEntity != null) {
                loadCurrentInController(
                        new LibraryRepository.CurrentTrack(currentTrackEntity, currentPracticeState),
                        true);
            }
        }
    }

    private void loadLibrary() {
        library.loadCurrent(new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.CurrentTrack current) {
                if (current != null) {
                    setCurrentTrack(current);
                } else {
                    File legacy = new File(getFilesDir(), "track.flac");
                    if (legacy.isFile()) track = legacy;
                }
                libraryReady = true;
                refreshLibrary();
                maybeInitializePlayback();
                handleIncomingIntent();
            }

            @Override public void onError(String message) {
                libraryReady = true;
                showError(getString(R.string.err_load_library, message));
                maybeInitializePlayback();
            }
        });
    }

    private void setCurrentTrack(LibraryRepository.CurrentTrack current) {
        currentTrackEntity = current.track;
        currentPracticeState = current.state;
        practiceView.setTrack(currentTrackEntity);
        miniPlayer.update(currentTrackEntity, snapshot);
        if (controller != null) {
            controller.setTrackMetadata(currentTrackEntity.title, currentTrackEntity.artist);
        }
        updateLibraryListPadding();
        track = null;
        try {
            track = library.fileFor(current.track);
        } catch (Exception error) {
            showError(getString(R.string.err_invalid_track_path, cleanMessage(error)));
        }
    }

    private void updateLibraryListPadding() {
        int bottom = UiUtil.dp(this, currentTrackEntity == null ? 96 : 168);
        libraryView.setListBottomPadding(bottom);
        settingsView.setBottomPadding(bottom);
    }

    private void loadCurrentInController(LibraryRepository.CurrentTrack current, boolean restore) {
        loadCurrentInController(current, restore, false, false);
    }

    private void loadCurrentInController(LibraryRepository.CurrentTrack current, boolean restore,
                                         boolean autoPlay, boolean restartUnlessLoop) {
        if (controller == null) return;
        boolean trackChanged = currentTrackEntity == null
                || !currentTrackEntity.id.equals(current.track.id);
        setCurrentTrack(current);
        if (track == null || !track.isFile()) {
            showError(getString(R.string.err_track_missing));
            return;
        }
        persistPlayback = true;
        restoringTrack = true;
        activeTrackGeneratingPercent = -1;
        final long restoreId = ++restoreGeneration;
        controller.setSilent(false);

        PracticeStateEntity state = current.state;
        boolean hasAccompFile = LibraryRepository.accompanimentFile(this, current.track.id).isFile();
        float savedMix = restore ? VocalMixHelper.clampMix((float) state.accompanimentMix) : 0.0f;
        boolean savedSolo = restore && hasAccompFile && state.vocalSolo;
        currentAccompanimentMix = hasAccompFile ? savedMix : 0.0f;
        currentVocalSolo = savedSolo;
        boolean activeLoop = restore && state.loopEnabled && state.loopEndFrame > state.loopStartFrame;
        long position = (!restore || restartUnlessLoop) ? 0L : Math.max(0, state.positionFrames);
        long previewPos = activeLoop
                ? Math.max(0L, state.loopStartFrame - state.leadFrames)
                : position;
        practiceView.prepareForTrackSwitch(current.track, current.state, hasAccompFile, previewPos);

        currentPitch = (int) Math.rint(state.semitones);
        currentSpeed = state.speed;
        boolean validBounds = state.loopStartFrame >= 0 && state.loopEndFrame > state.loopStartFrame;
        loopA = restore && (validBounds || (state.loopStartFrame >= 0 && state.loopEndFrame < 0))
                ? state.loopStartFrame : -1;
        loopB = restore && validBounds ? state.loopEndFrame : -1;
        if (restore) {
            currentLeadSec = state.leadFrames / (double) Math.max(1, current.track.sampleRate);
            currentGapSec = state.gapMs / 1000.0;
            currentTargetRounds = state.rounds;
        } else {
            currentLeadSec = 1.0;
            currentGapSec = 0.0;
            currentTargetRounds = 0;
        }
        practiceView.setLoopBounds(loopA, loopB);
        loadLyricsForTrack();
        if (trackChanged) refreshLibrary();

        String trackId = current.track.id;
        library.preparePlayback(current.track, new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.PlayableTrack playable) {
                if (restoreId != restoreGeneration || controller == null || currentTrackEntity == null
                        || !trackId.equals(currentTrackEntity.id)) {
                    return;
                }
                controller.load(playable.original, trackId, playable.accompaniment);
                if (playable.accompaniment != null && savedMix > 0.0f) {
                    controller.setAccompanimentMix(trackId, savedMix);
                }
                if (playable.accompaniment != null && savedSolo) {
                    controller.setVocalSolo(trackId, true);
                }
                controller.setParameters(state.semitones, state.speed);
                if (activeLoop) {
                    controller.setLoop(state.loopStartFrame, state.loopEndFrame,
                            state.leadFrames / (double) Math.max(1, current.track.sampleRate),
                            state.gapMs / 1000.0, state.rounds);
                }
                if (position > 0) controller.seekToFrame(position);
                if (autoPlay) controller.play();
                controller.afterPendingCommands(() -> {
                    if (restoreId != restoreGeneration) return;
                    restoringTrack = false;
                    PlaybackController.StateSnapshot ready = controller.getState();
                    if (ready != null) onState(ready);
                });
            }

            @Override public void onError(String message) {
                if (restoreId != restoreGeneration) return;
                restoringTrack = false;
                showError(getString(R.string.err_prepare_audio, message));
            }
        });
    }

    private void refreshLibrary() {
        if (library == null) return;
        library.listTrackItems(new LibraryRepository.Callback<>() {
            @Override public void onResult(List<LibraryRepository.TrackListItem> items) {
                String currentId = currentTrackEntity == null ? null : currentTrackEntity.id;
                if (currentId != null) {
                    for (LibraryRepository.TrackListItem item : items) {
                        if (!currentId.equals(item.track.id)) continue;
                        if (!item.track.title.equals(currentTrackEntity.title) ||
                                !java.util.Objects.equals(item.track.artist, currentTrackEntity.artist)) {
                            currentTrackEntity = item.track;
                            practiceView.setTrack(item.track);
                            miniPlayer.update(item.track, snapshot);
                        }
                        break;
                    }
                }
                boolean playing = snapshot != null && snapshot.isPlayingIntent();
                libraryView.setTracks(items, currentId, playing);
                boolean canSkip = libraryView.canSkipTracks();
                practiceView.setCanSkipTracks(canSkip);
                if (controller != null) controller.setCanSkipTracks(canSkip);
            }

            @Override public void onError(String message) {
                showError(getString(R.string.err_load_library, message));
            }
        });
    }

    private void refreshStorageSummary() {
        if (library == null) return;
        library.loadStorageSummary(new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.StorageSummary summary) {
                settingsView.showStorageSummary(summary);
            }

            @Override public void onError(String message) {}
        });
    }

    private void handleIncomingIntent() {
        if (incomingIntentHandled || library == null) return;
        String action = getAction();
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            uri = parcelableUri(getIntent(), Intent.EXTRA_STREAM);
            if (uri == null && getIntent().getClipData() != null
                    && getIntent().getClipData().getItemCount() > 0) {
                uri = getIntent().getClipData().getItemAt(0).getUri();
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = getIntent().getData();
        }
        Log.i("KareokeImport", "incoming action=" + action + " uri=" + uri);
        if (uri == null) return;
        incomingIntentHandled = true;
        importAudioUri(uri);
    }

    private void importAudioUri(Uri uri) {
        importAudioUri(uri, false);
    }

    private void importAudioUri(Uri uri, boolean fromQueue) {
        if (controller != null) controller.pause();
        showStatus(getString(R.string.err_importing));
        persistCurrentState();
        String name = displayName(uri);
        Log.i("KareokeImport", "import begin name=" + name + " uri=" + uri);
        library.importAudio(uri, name, new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.CurrentTrack current) {
                boolean moreQueued = !pendingImportQueue.isEmpty();
                if (!fromQueue || !moreQueued) {
                    loadCurrentInController(current, true);
                    openPractice();
                } else {
                    refreshLibrary();
                }
                showStatus(getString(R.string.msg_added_library, current.track.title));
                AutoLyricsCoordinator.get(MainActivity.this)
                        .enqueueAuto(java.util.Collections.singletonList(current.track.id));
                Log.i("KareokeImport", "import success track=" + current.track.id
                        + " format=" + current.track.format + " title=" + current.track.title);
                if (fromQueue && moreQueued) drainImportQueue();
            }

            @Override public void onError(String message) {
                showError(getString(R.string.err_import_failed, message));
                Log.e("KareokeImport", "import failed " + message);
                if (fromQueue && !pendingImportQueue.isEmpty()) drainImportQueue();
            }
        });
    }

    private void drainImportQueue() {
        Uri next = pendingImportQueue.poll();
        if (next != null) {
            importAudioUri(next, true);
        }
    }

    private void importStagedLibrary() {
        showStatus(getString(R.string.msg_batch_importing_flac));
        library.importStaged(new File(getFilesDir(), "import-staging"),
                new LibraryRepository.Callback<>() {
                    @Override public void onResult(List<LibraryRepository.CurrentTrack> imported) {
                        if (imported.isEmpty()) {
                            showError(getString(R.string.err_batch_import_none));
                            return;
                        }
                        loadCurrentInController(imported.get(imported.size() - 1), false);
                        refreshLibrary();
                        java.util.List<String> ids = new java.util.ArrayList<>(imported.size());
                        for (LibraryRepository.CurrentTrack item : imported) ids.add(item.track.id);
                        AutoLyricsCoordinator.get(MainActivity.this).enqueueAuto(ids);
                        showStatus(getString(R.string.msg_batch_imported_count, imported.size()));
                    }

                    @Override public void onError(String message) {
                        showError(getString(R.string.err_batch_import_failed, message));
                    }
                });
    }

    private void renameTrack(TrackEntity target, String value) {
        if (target == null) return;
        String displayName = value == null ? "" : value.trim();
        if (displayName.isEmpty()) {
            showError(getString(R.string.err_rename_empty));
            return;
        }
        TrackMetadataParser.Parsed parsed = TrackMetadataParser.parseFilename(displayName);
        renameTrackFields(target, parsed.title, parsed.artist);
    }

    private void renameTrackFields(TrackEntity target, String rawTitle, String rawArtist) {
        if (target == null) return;
        String title = TrackMetadataParser.normalizeText(rawTitle);
        if (title.isEmpty()) {
            showError(getString(R.string.err_title_empty));
            return;
        }
        String artist = TrackMetadataParser.normalizeArtist(rawArtist);
        String displayName = artist == null ? title : artist + " - " + title;
        library.renameTrack(target.id, displayName, title, artist,
                new LibraryRepository.Callback<>() {
                    @Override public void onResult(TrackEntity updated) {
                        if (currentTrackEntity != null && updated.id.equals(currentTrackEntity.id)) {
                            currentTrackEntity = updated;
                            practiceView.setTrack(updated);
                            miniPlayer.update(updated, snapshot);
                            if (controller != null) controller.setTrackMetadata(updated.title, updated.artist);
                        }
                        refreshLibrary();
                        showStatus(getString(R.string.msg_updated_track, updated.title));
                    }

                    @Override public void onError(String message) {
                        showError(getString(R.string.err_rename_failed, message));
                    }
                });
    }

    private static String displayLabel(TrackEntity track) {
        return track.artist == null || track.artist.isBlank()
                ? track.title : track.artist + " - " + track.title;
    }

    private void loadLyricsForTrack() {
        final long loadGen = ++lyricsLoadGeneration;
        if (library == null || currentTrackEntity == null) {
            currentLyrics = null;
            practiceView.setLyrics(null, true);
            return;
        }
        TrackEntity trackSnapshot = currentTrackEntity;
        String trackId = trackSnapshot.id;
        library.loadLyrics(trackId, new LibraryRepository.Callback<>() {
            @Override public void onResult(LyricsEntity lyrics) {
                if (loadGen != lyricsLoadGeneration || currentTrackEntity == null || !trackId.equals(currentTrackEntity.id)) {
                    return;
                }
                currentLyrics = lyrics;
                boolean showRomaji = getPreferences(MODE_PRIVATE).getBoolean("show_romaji", true);
                if (lyrics == null) {
                    practiceView.setLyrics(null, showRomaji);
                    return;
                }
                List<LrcParser.Line> parsed = LrcParser.parseStored(lyrics);
                List<String> plain = null;
                if (parsed.isEmpty()) {
                    plain = new java.util.ArrayList<>();
                    for (String raw : lyrics.rawText.replace("\uFEFF", "").split("\\r?\\n")) {
                        String value = raw.trim();
                        if (!value.isEmpty() && !value.startsWith("{")) plain.add(value);
                    }
                }
                library.loadRomajiAssets(trackSnapshot, parsed, plain, new LibraryRepository.Callback<>() {
                    @Override public void onResult(RomajiTextHelper.Assets assets) {
                        if (loadGen != lyricsLoadGeneration || currentTrackEntity == null || !trackId.equals(currentTrackEntity.id)) {
                            return;
                        }
                        practiceView.setLyrics(lyrics, assets, getPreferences(MODE_PRIVATE).getBoolean("show_romaji", true));
                    }

                    @Override public void onError(String message) {
                        if (loadGen != lyricsLoadGeneration || currentTrackEntity == null || !trackId.equals(currentTrackEntity.id)) {
                            return;
                        }
                        practiceView.setLyrics(lyrics, showRomaji);
                    }
                });
            }

            @Override public void onError(String message) {
                if (loadGen == lyricsLoadGeneration) {
                    showError(getString(R.string.err_read_lyrics, message));
                }
            }
        });
    }

    private void useSelectedLyricAsLoop() {
        if (currentLyrics == null || snapshot == null) {
            showError(getString(R.string.err_import_timed_lyrics_first));
            return;
        }
        List<LrcParser.Line> lines = LrcParser.parseStored(currentLyrics);
        int idx = practiceView.getCurrentOrBestLyricIndex();
        if (idx < 0 || idx >= lines.size()) {
            showError(getString(R.string.practice_no_lyric_at_pos));
            return;
        }
        long startFrame = Math.round(lines.get(idx).timeMs * snapshot.sampleRate / 1000.0);
        long endFrame = idx + 1 < lines.size()
                ? Math.round(lines.get(idx + 1).timeMs * snapshot.sampleRate / 1000.0)
                : snapshot.durationFrames;
        if (endFrame - startFrame < Math.round(0.5 * snapshot.sampleRate)) {
            showError(getString(R.string.practice_line_too_short));
            return;
        }
        loopA = startFrame;
        loopB = endFrame;
        practiceView.setLoopBounds(loopA, loopB);
        controller.setLoop(loopA, loopB, currentLeadSec, currentGapSec, currentTargetRounds);
        showStatus(getString(R.string.practice_selection_toast_single, lines.get(idx).text));
    }

    private void importLyricsForTarget(Uri uri, TrackEntity target) {
        if (target == null) {
            showError(getString(R.string.err_select_song_first));
            return;
        }
        showStatus(getString(R.string.msg_importing_lyrics));
        library.importLyrics(uri, target, new LibraryRepository.Callback<>() {
            @Override public void onResult(LyricsEntity lyrics) {
                if (currentTrackEntity != null && target.id.equals(currentTrackEntity.id)) {
                    currentLyrics = lyrics;
                    boolean showRomaji = getPreferences(MODE_PRIVATE).getBoolean("show_romaji", true);
                    practiceView.setLyrics(lyrics, showRomaji);
                }
                refreshLibrary();
                showStatus(getString(R.string.msg_lyrics_imported));
                AutoLyricsCoordinator.get(MainActivity.this)
                        .enqueueAuto(java.util.Collections.singletonList(target.id));
            }

            @Override public void onError(String message) {
                showError(getString(R.string.err_lyrics_import_failed, message));
            }
        });
    }

    private void importStagedLyrics() {
        showStatus(getString(R.string.msg_batch_importing_lrc));
        library.importStagedLyrics(new File(getFilesDir(), "lyrics-staging"),
                new LibraryRepository.Callback<>() {
                    @Override public void onResult(Integer count) {
                        loadLyricsForTrack();
                        refreshLibrary();
                        showStatus(getString(R.string.msg_batch_lyrics_imported, count));
                    }

                    @Override public void onError(String message) {
                        showError(getString(R.string.err_batch_lyrics_failed, message));
                    }
                });
    }

    private void replayCurrent() {
        if (controller == null || snapshot == null) return;
        long target = (snapshot.loopEnabled && loopA >= 0)
                ? Math.max(0L, loopA - snapshot.leadFrames)
                : 0L;
        controller.seekToFrame(target);
        if (!snapshot.isPlayingIntent()) {
            controller.play();
        }
    }

    private boolean hasValidLoopBounds() {
        return snapshot != null && loopA >= 0 && loopB > loopA
                && (loopB - loopA) >= Math.round(0.5 * Math.max(1, snapshot.sampleRate));
    }

    private void applyLoop() {
        if (!hasValidLoopBounds()) {
            showError(getString(R.string.err_valid_ab_first));
            return;
        }
        controller.setLoop(loopA, loopB, currentLeadSec, currentGapSec, currentTargetRounds);
    }

    private boolean hasCurrentAccompaniment() {
        return !restoringTrack && snapshot != null && currentTrackEntity != null
                && currentTrackEntity.id.equals(snapshot.trackId)
                && snapshot.accompanimentAvailable;
    }

    @Override public void onState(PlaybackController.StateSnapshot current) {
        snapshot = current;
        if (restoringTrack) return;

        if (current.loopEnabled) {
            loopA = current.loopStartFrames;
            loopB = current.loopEndFrames;
            practiceView.setLoopBounds(loopA, loopB);
        }
        currentPitch = (int) Math.rint(current.semitones);
        currentSpeed = current.speed;

        boolean hasAccomp = hasCurrentAccompaniment();
        currentAccompanimentMix = hasAccomp ? current.accompanimentMix : 0.0f;
        currentVocalSolo = hasAccomp && current.vocalSolo;
        practiceView.updateState(current, hasAccomp, activeTrackGeneratingPercent);
        miniPlayer.update(currentTrackEntity, current);
        updateKeepScreenOn();

        String currentId = currentTrackEntity == null ? null : currentTrackEntity.id;
        libraryView.setPlaybackActive(currentId, current.isPlayingIntent());

        if (activePitchSpeedSheet != null && activePitchSpeedSheet.isShowing()) {
            activePitchSpeedSheet.updatePlayState(current.isPlayingIntent());
        }
        if (activeLoopSheet != null && activeLoopSheet.isShowing()) {
            activeLoopSheet.updatePlayState(current.isPlayingIntent());
        }
        if (activeVocalMixSheet != null && activeVocalMixSheet.isShowing()) {
            activeVocalMixSheet.updatePlayState(current.isPlayingIntent());
            activeVocalMixSheet.updateAccompanimentState(
                    hasAccomp,
                    AccompanimentModelStore.hasReadyModel(this),
                    hasAccomp ? -1 : activeTrackGeneratingPercent,
                    current.vocalPercent(),
                    hasAccomp && current.vocalSolo);
        }

        currentPracticeState = new PracticeStateEntity(
                1,
                currentTrackEntity == null ? "" : currentTrackEntity.id,
                current.positionFrames,
                current.semitones,
                current.speed,
                current.loopEnabled,
                loopA,
                loopB,
                current.leadFrames,
                current.gapMs,
                current.targetRounds,
                currentAccompanimentMix,
                currentVocalSolo,
                System.currentTimeMillis());

        long now = SystemClock.elapsedRealtime();
        boolean persistState = current.state == PlaybackController.State.PLAYING
                || current.state == PlaybackController.State.WAITING
                || current.state == PlaybackController.State.PAUSED
                || current.state == PlaybackController.State.COMPLETE;
        if (persistPlayback && currentTrackEntity != null && persistState
                && (now - lastStatePersistedAt >= 2000 || !current.isPlayingIntent())) {
            lastStatePersistedAt = now;
            library.savePracticeState(currentTrackEntity, current.positionFrames,
                    current.semitones, current.speed, current.loopEnabled,
                    loopA, loopB, current.leadFrames, current.gapMs, current.targetRounds,
                    currentAccompanimentMix, currentVocalSolo);
        }
    }

    @Override public void onError(String message) {
        showError(message);
    }

    @Override public void onSkipTrack(int delta) {
        skipTrack(delta);
    }

    @Override public void onTrackCompleted() {
        handleSequenceTrackCompleted();
    }

    private void persistCurrentState() {
        if (!persistPlayback || restoringTrack || currentTrackEntity == null || snapshot == null) return;
        library.savePracticeState(currentTrackEntity, snapshot.positionFrames,
                snapshot.semitones, snapshot.speed, snapshot.loopEnabled,
                loopA, loopB, snapshot.leadFrames, snapshot.gapMs, snapshot.targetRounds,
                currentAccompanimentMix, currentVocalSolo);
    }

    private void updateAccompanimentRefresh() {
        ++accompanimentRefreshGeneration;
        main.removeCallbacks(refreshAccompaniment);
        boolean needRefresh = resumed && library != null
                && (currentTab == 1
                || activeTrackGeneratingPercent >= 0
                || AccompanimentModelStore.hasReadyModel(this)
                || (practiceView != null && practiceView.isVisible() && !hasCurrentAccompaniment()));
        if (needRefresh) {
            main.post(refreshAccompaniment);
        }
    }

    private void refreshAccompanimentOverview() {
        int generation = accompanimentRefreshGeneration;
        library.loadAccompanimentOverview(new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.AccompanimentOverview overview) {
                if (generation != accompanimentRefreshGeneration) return;
                settingsView.showAccompanimentOverview(overview);
                if (currentTrackEntity != null && currentTrackEntity.id.equals(overview.activeTrackId)) {
                    activeTrackGeneratingPercent = overview.percent;
                } else {
                    activeTrackGeneratingPercent = -1;
                }
                libraryView.updateLiveAccompaniment(
                        overview.activeTrackId,
                        overview.percent,
                        AccompanimentModelStore.failedTrackIds(MainActivity.this));
                if (snapshot != null) {
                    practiceView.updateState(snapshot, hasCurrentAccompaniment(), activeTrackGeneratingPercent);
                }
                refreshVocalMixSheetState();
                boolean pollFast = overview.activeTitle != null || activeTrackGeneratingPercent >= 0;
                if (currentTab == 1 || pollFast || (practiceView != null && practiceView.isVisible() && !hasCurrentAccompaniment())) {
                    main.postDelayed(refreshAccompaniment, pollFast ? 1_000 : 2_500);
                }
            }

            @Override public void onError(String message) {
                if (generation != accompanimentRefreshGeneration) return;
                settingsView.showAccompanimentUnavailable();
                main.postDelayed(refreshAccompaniment, 2_500);
            }
        });
    }

    private void showError(String message) {
        if (practiceView != null && practiceView.isVisible()) {
            practiceView.showToastPill(message, true);
        } else {
            showGlobalStatusPill(message, true);
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showStatus(String message) {
        if (practiceView != null && practiceView.isVisible()) {
            practiceView.showToastPill(message, false);
            return;
        }
        showGlobalStatusPill(message, false);
    }

    private void showGlobalStatusPill(String message, boolean isError) {
        if (globalStatusPill == null || message == null || message.isBlank()) return;
        main.removeCallbacks(hideGlobalStatusPill);
        globalStatusPill.animate().cancel();
        globalStatusPill.setText(message);
        if (palette != null) {
            globalStatusPill.setTextColor(isError ? palette.danger : palette.ink);
            globalStatusPill.setBackground(UiUtil.roundedStroke(
                    this,
                    isError ? palette.dangerTint : palette.surfaceElevated,
                    isError ? palette.danger : palette.outlineSubtle,
                    1f, 18f));
        }
        globalStatusPill.setVisibility(View.VISIBLE);
        globalStatusPill.setAlpha(0f);
        globalStatusPill.animate().alpha(1f).setDuration(180).withEndAction(null).start();
        main.postDelayed(hideGlobalStatusPill, 2200);
    }

    private void updateKeepScreenOn() {
        boolean keepOn = resumed
                && practiceView != null && practiceView.isVisible()
                && snapshot != null && snapshot.isPlayingIntent();
        if (keepOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void skipTrack(int delta) {
        if (library == null || libraryView == null) return;
        String currentId = currentTrackEntity == null ? null : currentTrackEntity.id;
        TrackEntity nextTrack = libraryView.findAdjacentTrack(currentId, delta);
        if (nextTrack == null) {
            showStatus(getString(R.string.msg_no_other_track));
            return;
        }
        switchToTrack(nextTrack, true);
    }

    private void handleSequenceTrackCompleted() {
        if (playbackEndMode != PlaybackEndMode.SEQUENCE || library == null || libraryView == null) return;
        String currentId = currentTrackEntity == null ? null : currentTrackEntity.id;
        TrackEntity nextTrack = libraryView.findAdjacentTrack(currentId, 1);
        if (nextTrack != null && !nextTrack.id.equals(currentId)) {
            switchToTrack(nextTrack, true);
        } else if (controller != null) {
            controller.seekToFrame(0);
            controller.play();
        }
    }

    private void switchToTrack(TrackEntity target, boolean autoPlay) {
        if (target == null || library == null) return;
        persistCurrentState();
        library.selectTrack(target.id, new LibraryRepository.Callback<>() {
            @Override public void onResult(LibraryRepository.CurrentTrack loaded) {
                if (isDestroyed()) return;
                loadCurrentInController(loaded, true, autoPlay, true);
            }

            @Override public void onError(String message) {
                showError(getString(R.string.err_switch_track, message));
            }
        });
    }

    private void cyclePlaybackEndMode() {
        playbackEndMode = playbackEndMode.next();
        PlaybackEndMode.save(this, playbackEndMode);
        if (controller != null) controller.setPlaybackEndMode(playbackEndMode);
        if (practiceView != null) {
            practiceView.setPlaybackEndMode(playbackEndMode);
            if (practiceView.isVisible()) {
                practiceView.showToastPill(getString(playbackEndMode.labelRes), false);
            }
        }
    }

    private void navigateToModelDownload() {
        if (activeVocalMixSheet != null && activeVocalMixSheet.isShowing()) {
            activeVocalMixSheet.dismiss();
        }
        if (practiceView != null && practiceView.isVisible()) {
            practiceView.hide(true);
            updateKeepScreenOn();
        }
        selectTab(1, true);
        if (settingsView != null) {
            settingsView.scrollToAccompanimentCard();
        }
    }

    private void refreshModelUi() {
        if (settingsView != null && !modelDownloadInFlight) {
            settingsView.showModelIdle(
                    AccompanimentModelStore.hasReadyModel(this),
                    AccompanimentModelStore.readyModelBytes(this));
        }
        refreshVocalMixSheetState();
    }

    private void refreshVocalMixSheetState() {
        if (activeVocalMixSheet != null && activeVocalMixSheet.isShowing()) {
            boolean hasAccomp = hasCurrentAccompaniment();
            int pct = hasAccomp && snapshot != null
                    ? snapshot.vocalPercent()
                    : (hasAccomp ? VocalMixHelper.vocalPercentFromMix(currentAccompanimentMix) : 100);
            boolean solo = hasAccomp && (snapshot != null ? snapshot.vocalSolo : currentVocalSolo);
            activeVocalMixSheet.updateAccompanimentState(
                    hasAccomp,
                    AccompanimentModelStore.hasReadyModel(this),
                    hasAccomp ? -1 : activeTrackGeneratingPercent,
                    pct,
                    solo);
        }
    }

    private void runStartupModelMigration() {
        renderTester.execute(() -> {
            boolean migrated = AccompanimentModelStore.migrateLegacyIfPresent(getApplicationContext());
            main.post(() -> {
                if (isDestroyed()) return;
                refreshModelUi();
                if (migrated) {
                    AccompanimentJobs.request(MainActivity.this);
                    updateAccompanimentRefresh();
                }
            });
        });
    }

    private void startModelDownload() {
        if (modelDownloadInFlight) return;
        modelDownloadInFlight = true;
        if (settingsView != null) {
            settingsView.showModelDownloading(0, 0L, AccompanimentModelStore.HT_APPROX_BYTES);
        }
        activeModelDownloadCancel = AccompanimentModelStore.downloadModel(this, new AccompanimentModelStore.DownloadCallback() {
            @Override public void onProgress(long bytesWritten, long totalBytes) {
                if (isDestroyed() || !modelDownloadInFlight) return;
                int pct = totalBytes > 0 ? (int) Math.min(100L, bytesWritten * 100L / totalBytes) : 0;
                if (settingsView != null) settingsView.showModelDownloading(pct, bytesWritten, totalBytes);
            }

            @Override public void onVerifying() {
                if (isDestroyed() || !modelDownloadInFlight) return;
                if (settingsView != null) settingsView.showModelVerifying();
            }

            @Override public void onReady(File modelFile) {
                if (isDestroyed()) return;
                modelDownloadInFlight = false;
                refreshModelUi();
                showStatus(getString(R.string.msg_model_ready));
                AccompanimentJobs.request(MainActivity.this);
                updateAccompanimentRefresh();
            }

            @Override public void onCancelled() {
                if (isDestroyed()) return;
                modelDownloadInFlight = false;
                refreshModelUi();
                showStatus(getString(R.string.msg_model_download_cancelled));
            }

            @Override public void onError(String message) {
                if (isDestroyed()) return;
                modelDownloadInFlight = false;
                if (settingsView != null) {
                    settingsView.showModelError(
                            AccompanimentModelStore.hasReadyModel(MainActivity.this),
                            AccompanimentModelStore.readyModelBytes(MainActivity.this),
                            message);
                }
                refreshVocalMixSheetState();
                showError(message);
            }
        });
    }

    private void cancelModelDownload() {
        if (activeModelDownloadCancel != null) {
            activeModelDownloadCancel.set(true);
        }
    }

    private void confirmDeleteModel() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_model_confirm_title)
                .setMessage(R.string.delete_model_confirm_msg)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, which) -> {
                    AccompanimentJobs.cancelAll(this);
                    AccompanimentJobs.setAutoEnabled(this, false);
                    AccompanimentModelStore.deleteModel(this);
                    refreshModelUi();
                    updateAccompanimentRefresh();
                    showStatus(getString(R.string.msg_model_deleted));
                })
                .show();
    }

    private void registerAccompanimentReceiver() {
        if (accompanimentReceiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(AccompanimentJobs.READY);
        filter.addAction(AccompanimentJobs.FAILED);
        ContextCompat.registerReceiver(this, accompanimentReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        accompanimentReceiverRegistered = true;
    }

    private void chooseFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/octet-stream"})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent, SELECT_FLAC);
    }

    private void chooseLyrics(TrackEntity target) {
        pendingLyricsTargetTrack = target;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent, SELECT_LYRICS);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == SELECT_FLAC) {
            android.content.ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) pendingImportQueue.add(u);
                }
                drainImportQueue();
            } else if (data.getData() != null) {
                importAudioUri(data.getData());
            }
        } else if (request == SELECT_LYRICS && data.getData() != null) {
            TrackEntity target = pendingLyricsTargetTrack != null ? pendingLyricsTargetTrack : currentTrackEntity;
            pendingLyricsTargetTrack = null;
            importLyricsForTarget(data.getData(), target);
        } else if (request == SELECT_ACCOMPANIMENT && data.getData() != null) {
            TrackEntity target = pendingAccompanimentTargetTrack != null ? pendingAccompanimentTargetTrack : currentTrackEntity;
            pendingAccompanimentTargetTrack = null;
            importAccompanimentForTarget(data.getData(), target);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        updateKeepScreenOn();
        refreshModelUi();
        updateAccompanimentRefresh();
        if (activeTransferSheet != null) activeTransferSheet.onResume();
    }

    @Override protected void onPause() {
        if (pairingDialog != null) { pairingDialog.dismiss(); pairingDialog = null; }
        resumed = false;
        updateKeepScreenOn();
        updateAccompanimentRefresh();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (activeModelDownloadCancel != null) activeModelDownloadCancel.set(true);
        if (accompanimentReceiverRegistered) {
            unregisterReceiver(accompanimentReceiver);
            accompanimentReceiverRegistered = false;
        }
        DevicePairing.stopObservingLibrary(peerLibraryChanged);
        AutoLyricsCoordinator.get(this).removeListener(autoLyricsListener);
        main.removeCallbacks(refreshAfterSync);
        main.removeCallbacks(hideGlobalStatusPill);
        if (controller != null) controller.clearListener(this);
        if (bound) {
            unbindService(serviceConnection);
            bound = false;
        }
        persistCurrentState();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (activeTransferSheet != null) activeTransferSheet.dismiss();
        if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) activeUpdateDialog.dismiss();
        if (activePitchSpeedSheet != null && activePitchSpeedSheet.isShowing()) activePitchSpeedSheet.dismiss();
        if (activeLoopSheet != null && activeLoopSheet.isShowing()) activeLoopSheet.dismiss();
        if (activeVocalMixSheet != null && activeVocalMixSheet.isShowing()) activeVocalMixSheet.dismiss();
        if (pairingDialog != null && pairingDialog.isShowing()) pairingDialog.dismiss();
        if (library != null) library.close();
        renderTester.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        incomingIntentHandled = false;
        handleIncomingIntent();
    }

    // --- Automated smoke / instrumentation hooks preserved from v1.0 ---

    private void runPlaybackParameterTest(double pitch, double speed, int seconds) {
        awaitAudioReady(0, () -> {
            controller.setParameters(pitch, speed);
            controller.play();
            Log.i("KareokeTest", "playback_parameter_test start pitch=" + pitch + " speed=" + speed);
            main.postDelayed(() -> {
                controller.pause();
                main.postDelayed(() -> Log.i("KareokeTest",
                        "playback_parameter_test end position="
                                + (snapshot == null ? -1 : snapshot.positionFrames)
                                + " rate=" + (snapshot == null ? -1 : snapshot.sampleRate)
                                + " speed=" + (snapshot == null ? -1 : snapshot.speed)
                                + " loop=" + (snapshot != null && snapshot.loopEnabled)),
                        500);
            }, Math.max(2, seconds) * 1000L);
        });
    }

    private void awaitAudioReady(int attempt, Runnable action) {
        if (snapshot != null && snapshot.durationFrames > 0) {
            action.run();
        } else if (attempt < 60) {
            main.postDelayed(() -> awaitAudioReady(attempt + 1, action), 100);
        } else {
            Log.e("KareokeTest", "audio ready timeout");
        }
    }

    private void runFullRenderTest(File file) {
        renderTester.execute(() -> {
            long engine = 0;
            long frames = 0;
            long begin = SystemClock.elapsedRealtime();
            try {
                engine = NativeEngine.open(file.getAbsolutePath());
                NativeEngine.configure(engine, 0, NativeEngine.totalFrames(engine), -3, 1);
                float[] samples = new float[1024];
                int count;
                while ((count = NativeEngine.render(engine, samples)) >= 0) frames += count;
                Log.i("KareokeProbe", "full-render frames=" + frames + " elapsed_ms="
                        + (SystemClock.elapsedRealtime() - begin));
            } catch (Exception error) {
                Log.e("KareokeProbe", "full-render failed", error);
            } finally {
                if (engine != 0) NativeEngine.close(engine);
            }
        });
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    String value = cursor.getString(column);
                    if (value != null && !value.isBlank()) return value;
                }
            }
        } catch (Exception ignored) {}
        String segment = uri.getLastPathSegment();
        return segment == null || segment.isBlank() ? "import.flac" : segment;
    }

    @SuppressWarnings("deprecation")
    private static Uri parcelableUri(Intent intent, String key) {
        if (Build.VERSION.SDK_INT >= 33) return intent.getParcelableExtra(key, Uri.class);
        return (Uri) intent.getParcelableExtra(key);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9);
        }
    }

    private String getAction() {
        String action = getIntent().getAction();
        return action == null ? "" : action;
    }

    private boolean isDebugTestAction(String expected) {
        return BuildConfig.DEBUG && expected.equals(getAction());
    }

    private static String cleanMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}

package dev.kareoke.prototype.ui.practice;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSmoothScroller;
import androidx.recyclerview.widget.RecyclerView;
import dev.kareoke.prototype.LrcParser;
import dev.kareoke.prototype.LyricsEntity;
import dev.kareoke.prototype.PlaybackController;
import dev.kareoke.prototype.PlaybackEndMode;
import dev.kareoke.prototype.PracticeStateEntity;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.TrackEntity;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.IntegratedTimelineView;
import dev.kareoke.prototype.ui.widgets.VocalMixPillView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen immersive practice studio with feathered lyrics, inline multi-line selection,
 * integrated AB timeline, and unified Morandi transport cockpit.
 */
public final class PracticeViewController {
    public interface Listener {
        void onCollapseRequested();
        void onMoreMenuRequested();
        void onToggleRomaji();
        void onImportLyricsRequested();
        void onSeekToFrame(long frame);
        void onPrevTrackRequested();
        void onNextTrackRequested();
        void onCyclePlaybackEndMode();
        void onReplayRequested();
        void onPlayPauseRequested();
        void onLoopButtonClicked();
        void onOpenPitchSpeedSheet();
        void onOpenLoopSheet();
        void onQuickCycleVocalMix();
        void onOpenVocalMixSheet();
        void onOpenAccompanimentSettings();
        void onApplyLineRangeLoop(long startFrame, long endFrame);
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final LinearLayout root;
    private final LinearLayout headerBar;
    private final ImageView collapseBtn;
    private final TextView titleView;
    private final TextView artistView;
    private final ImageView endModeBtn;
    private final TextView romajiBtn;
    private final ImageView moreBtn;

    // Inline multi-line selection banner
    private final LinearLayout selectionBanner;
    private final TextView selectionLabel;
    private final TextView selectionApplyBtn;
    private final TextView selectionCancelBtn;

    // Lyrics area
    private final FrameLayout lyricsStage;
    private final RecyclerView lyricsRecycler;
    private final LinearLayoutManager lyricsLayoutManager;
    private final LyricsAdapter lyricsAdapter;
    private final View topFade;
    private final View bottomFade;
    private final LinearLayout noLyricsBox;
    private final ImageView noLyricsIcon;
    private final TextView noLyricsTitle;
    private final TextView noLyricsDesc;
    private final Button importLyricsBtn;
    private TextView backToCurrentBtn;
    private TextView statusPill;

    // Bottom cockpit
    private final LinearLayout cockpit;
    private final IntegratedTimelineView timeline;
    private final TextView timeCurrent;
    private final TextView timeLoopBadge;
    private final TextView timeDuration;
    private final ImageView prevTrackBtn;
    private final ImageView replayBtn;
    private final ImageView playPauseBtn;
    private final ImageView loopBtn;
    private final ImageView nextTrackBtn;
    private final TextView pitchSpeedPill;
    private final VocalMixPillView vocalMixPill;
    private final TextView accompProgressPill;
    private final TextView loopSheetPill;

    private ThemePalette palette;
    private TrackEntity currentTrack;
    private PlaybackController.StateSnapshot snapshot;
    private final List<LrcParser.Line> lyricLines = new ArrayList<>();
    private LyricsEntity currentLyrics;
    private int currentLyricIndex = -1;
    private long loopA = -1;
    private long loopB = -1;
    private boolean canSkipTracks = false;
    private PlaybackEndMode playbackEndMode = PlaybackEndMode.STOP;
    private int lastGeneratingPercent = -1;

    private boolean selectionMode = false;
    private int selectionAnchor = -1;
    private int selectionStart = -1;
    private int selectionEnd = -1;

    private boolean userScrollingLyrics = false;
    private long statusPinnedUntil = 0L;
    private float dragStartY = 0f;

    private final Runnable resumeAutoScroll = () -> {
        userScrollingLyrics = false;
        backToCurrentBtn.setVisibility(View.GONE);
    };

    private final Runnable hideStatusPill = () -> {
        if (SystemClock.elapsedRealtime() >= statusPinnedUntil) {
            statusPill.animate().alpha(0f).setDuration(220)
                    .withEndAction(() -> statusPill.setVisibility(View.GONE)).start();
        }
    };

    @SuppressLint("ClickableViewAccessibility")
    public PracticeViewController(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClickable(true);
        root.setVisibility(View.GONE);

        // 1. Top header (supports drag down to collapse)
        headerBar = new LinearLayout(context);
        headerBar.setOrientation(LinearLayout.HORIZONTAL);
        headerBar.setGravity(Gravity.CENTER_VERTICAL);
        headerBar.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 10),
                UiUtil.dp(context, 14), UiUtil.dp(context, 6));

        collapseBtn = new ImageView(context);
        collapseBtn.setScaleType(ImageView.ScaleType.CENTER);
        collapseBtn.setImageResource(R.drawable.ic_chevron_down);
        collapseBtn.setContentDescription(context.getString(R.string.cd_back_to_library));
        collapseBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onCollapseRequested();
        });
        UiUtil.attachSpringPress(collapseBtn);
        headerBar.addView(collapseBtn, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 44), UiUtil.dp(context, 44)));

        LinearLayout titleBox = new LinearLayout(context);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setGravity(Gravity.CENTER);
        titleBox.setPadding(UiUtil.dp(context, 8), 0, UiUtil.dp(context, 8), 0);

        titleView = new TextView(context);
        titleView.setText(R.string.practice_title_default);
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleView);

        artistView = new TextView(context);
        artistView.setTextSize(12.5f);
        artistView.setGravity(Gravity.CENTER);
        artistView.setSingleLine(true);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        artistView.setVisibility(View.GONE);
        titleBox.addView(artistView);
        headerBar.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1f));

        endModeBtn = new ImageView(context);
        endModeBtn.setScaleType(ImageView.ScaleType.CENTER);
        endModeBtn.setImageResource(playbackEndMode.iconRes);
        endModeBtn.setContentDescription(context.getString(
                R.string.cd_playback_end_mode, context.getString(playbackEndMode.labelRes)));
        endModeBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onCyclePlaybackEndMode();
        });
        UiUtil.attachSpringPress(endModeBtn);
        LinearLayout.LayoutParams endModeLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 36), UiUtil.dp(context, 36));
        endModeLp.setMarginEnd(UiUtil.dp(context, 6));
        headerBar.addView(endModeBtn, endModeLp);

        romajiBtn = new TextView(context);
        romajiBtn.setText("あ");
        romajiBtn.setTextSize(14);
        romajiBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        romajiBtn.setGravity(Gravity.CENTER);
        romajiBtn.setVisibility(View.GONE);
        romajiBtn.setContentDescription(context.getString(R.string.cd_toggle_romaji));
        romajiBtn.setPadding(UiUtil.dp(context, 11), UiUtil.dp(context, 6),
                UiUtil.dp(context, 11), UiUtil.dp(context, 6));
        romajiBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onToggleRomaji();
        });
        UiUtil.attachSpringPress(romajiBtn);
        LinearLayout.LayoutParams romaLp = new LinearLayout.LayoutParams(-2, UiUtil.dp(context, 34));
        romaLp.setMarginEnd(UiUtil.dp(context, 6));
        headerBar.addView(romajiBtn, romaLp);

        moreBtn = new ImageView(context);
        moreBtn.setScaleType(ImageView.ScaleType.CENTER);
        moreBtn.setImageResource(R.drawable.ic_more);
        moreBtn.setContentDescription(context.getString(R.string.cd_more_song_options));
        moreBtn.setOnClickListener(v -> listener.onMoreMenuRequested());
        UiUtil.attachSpringPress(moreBtn);
        headerBar.addView(moreBtn, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 44), UiUtil.dp(context, 44)));

        headerBar.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragStartY = event.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dy = Math.max(0f, event.getRawY() - dragStartY);
                    if (dy > UiUtil.dp(context, 12)) {
                        root.setTranslationY(dy * 0.65f);
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                    float totalDy = event.getRawY() - dragStartY;
                    if (totalDy > UiUtil.dp(context, 96)) {
                        listener.onCollapseRequested();
                    } else if (root.getTranslationY() > 0f) {
                        root.animate().translationY(0f).setDuration(180).start();
                    } else {
                        v.performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (root.getTranslationY() > 0f) {
                        root.animate().translationY(0f).setDuration(180).start();
                    }
                    return true;
                default:
                    return false;
            }
        });
        root.addView(headerBar);

        // 2. Inline multi-line selection banner
        selectionBanner = new LinearLayout(context);
        selectionBanner.setOrientation(LinearLayout.HORIZONTAL);
        selectionBanner.setGravity(Gravity.CENTER_VERTICAL);
        selectionBanner.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 8),
                UiUtil.dp(context, 10), UiUtil.dp(context, 8));
        selectionBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams selLp = new LinearLayout.LayoutParams(-1, -2);
        selLp.setMargins(UiUtil.dp(context, 18), UiUtil.dp(context, 4),
                UiUtil.dp(context, 18), UiUtil.dp(context, 4));

        selectionLabel = new TextView(context);
        selectionLabel.setTextSize(13);
        selectionLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        selectionBanner.addView(selectionLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        selectionApplyBtn = new TextView(context);
        selectionApplyBtn.setText(R.string.practice_selection_apply);
        selectionApplyBtn.setTextSize(13);
        selectionApplyBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        selectionApplyBtn.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 6),
                UiUtil.dp(context, 12), UiUtil.dp(context, 6));
        selectionApplyBtn.setOnClickListener(v -> applyInlineSelection());
        LinearLayout.LayoutParams applyLp = new LinearLayout.LayoutParams(-2, -2);
        applyLp.setMarginEnd(UiUtil.dp(context, 6));
        selectionBanner.addView(selectionApplyBtn, applyLp);

        selectionCancelBtn = new TextView(context);
        selectionCancelBtn.setText(R.string.action_cancel);
        selectionCancelBtn.setTextSize(13);
        selectionCancelBtn.setPadding(UiUtil.dp(context, 10), UiUtil.dp(context, 6),
                UiUtil.dp(context, 10), UiUtil.dp(context, 6));
        selectionCancelBtn.setOnClickListener(v -> exitSelectionMode());
        selectionBanner.addView(selectionCancelBtn);
        root.addView(selectionBanner, selLp);

        // 3. Immersive lyrics stage
        lyricsStage = new FrameLayout(context);
        lyricsLayoutManager = new LinearLayoutManager(context);
        lyricsAdapter = new LyricsAdapter(new LyricsAdapter.Listener() {
            @Override public void onLineClicked(int index) {
                if (selectionMode) {
                    updateSelectionRange(index);
                } else {
                    seekToLyricIndex(index);
                }
            }

            @Override public void onLineLongClicked(int index) {
                enterOrExtendSelectionMode(index);
            }
        });
        lyricsRecycler = new RecyclerView(context);
        lyricsRecycler.setLayoutManager(lyricsLayoutManager);
        lyricsRecycler.setAdapter(lyricsAdapter);
        lyricsRecycler.setItemAnimator(null);
        lyricsRecycler.setClipToPadding(false);
        lyricsRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        lyricsRecycler.setPadding(UiUtil.dp(context, 16), UiUtil.dp(context, 48),
                UiUtil.dp(context, 16), UiUtil.dp(context, 56));
        lyricsRecycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    userScrollingLyrics = true;
                    main.removeCallbacks(resumeAutoScroll);
                    if (lyricsAdapter.isTimedMode() && currentLyricIndex >= 0) {
                        backToCurrentBtn.setVisibility(View.VISIBLE);
                    }
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE && userScrollingLyrics) {
                    main.removeCallbacks(resumeAutoScroll);
                    main.postDelayed(resumeAutoScroll, 3200);
                }
            }
        });
        lyricsStage.addView(lyricsRecycler, new FrameLayout.LayoutParams(-1, -1));

        topFade = new View(context);
        lyricsStage.addView(topFade, new FrameLayout.LayoutParams(-1, UiUtil.dp(context, 36), Gravity.TOP));

        bottomFade = new View(context);
        lyricsStage.addView(bottomFade, new FrameLayout.LayoutParams(-1, UiUtil.dp(context, 36), Gravity.BOTTOM));

        noLyricsBox = new LinearLayout(context);
        noLyricsBox.setOrientation(LinearLayout.VERTICAL);
        noLyricsBox.setGravity(Gravity.CENTER);
        noLyricsBox.setPadding(UiUtil.dp(context, 28), 0, UiUtil.dp(context, 28), 0);
        noLyricsBox.setVisibility(View.GONE);

        noLyricsIcon = new ImageView(context);
        noLyricsIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        noLyricsBox.addView(noLyricsIcon, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 42), UiUtil.dp(context, 42)));

        noLyricsTitle = new TextView(context);
        noLyricsTitle.setText(R.string.practice_no_lyrics_title);
        noLyricsTitle.setTextSize(17);
        noLyricsTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        noLyricsTitle.setGravity(Gravity.CENTER);
        noLyricsTitle.setPadding(0, UiUtil.dp(context, 12), 0, UiUtil.dp(context, 6));
        noLyricsBox.addView(noLyricsTitle);

        noLyricsDesc = new TextView(context);
        noLyricsDesc.setText(R.string.practice_no_lyrics_desc);
        noLyricsDesc.setTextSize(13.5f);
        noLyricsDesc.setGravity(Gravity.CENTER);
        noLyricsBox.addView(noLyricsDesc);

        importLyricsBtn = new Button(context);
        importLyricsBtn.setText(R.string.practice_import_lyrics);
        importLyricsBtn.setAllCaps(false);
        importLyricsBtn.setStateListAnimator(null);
        importLyricsBtn.setMinHeight(UiUtil.dp(context, 44));
        importLyricsBtn.setPadding(UiUtil.dp(context, 22), 0, UiUtil.dp(context, 22), 0);
        importLyricsBtn.setOnClickListener(v -> listener.onImportLyricsRequested());
        UiUtil.attachSpringPress(importLyricsBtn);
        LinearLayout.LayoutParams impLp = new LinearLayout.LayoutParams(-2, -2);
        impLp.topMargin = UiUtil.dp(context, 18);
        noLyricsBox.addView(importLyricsBtn, impLp);
        lyricsStage.addView(noLyricsBox, new FrameLayout.LayoutParams(-1, -1));

        backToCurrentBtn = new TextView(context);
        backToCurrentBtn.setText(R.string.action_back_to_current_lyric);
        backToCurrentBtn.setTextSize(12.5f);
        backToCurrentBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        backToCurrentBtn.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 7),
                UiUtil.dp(context, 12), UiUtil.dp(context, 7));
        backToCurrentBtn.setVisibility(View.GONE);
        backToCurrentBtn.setOnClickListener(v -> {
            main.removeCallbacks(resumeAutoScroll);
            userScrollingLyrics = false;
            backToCurrentBtn.setVisibility(View.GONE);
            scrollToCurrentLyric(true);
        });
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        backLp.setMargins(0, 0, UiUtil.dp(context, 18), UiUtil.dp(context, 14));
        lyricsStage.addView(backToCurrentBtn, backLp);

        statusPill = new TextView(context);
        statusPill.setTextSize(12.5f);
        statusPill.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        statusPill.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 7),
                UiUtil.dp(context, 14), UiUtil.dp(context, 7));
        statusPill.setElevation(UiUtil.dpf(context, 3f));
        statusPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        stLp.bottomMargin = UiUtil.dp(context, 10);
        lyricsStage.addView(statusPill, stLp);

        root.addView(lyricsStage, new LinearLayout.LayoutParams(-1, 0, 1f));

        // 4. Bottom practice cockpit
        cockpit = new LinearLayout(context);
        cockpit.setOrientation(LinearLayout.VERTICAL);
        cockpit.setPadding(UiUtil.dp(context, 18), UiUtil.dp(context, 6),
                UiUtil.dp(context, 18), UiUtil.dp(context, 18));

        timeline = new IntegratedTimelineView(context);
        timeline.setEnabled(false);
        timeline.setListener(new IntegratedTimelineView.Listener() {
            @Override public void onScrubStart() {}
            @Override public void onScrubProgress(float fraction) {
                if (snapshot != null && snapshot.durationFrames > 0) {
                    long target = Math.round(snapshot.durationFrames * (double) fraction);
                    timeCurrent.setText(UiUtil.formatTimeExact(target, snapshot.sampleRate));
                }
            }
            @Override public void onScrubEnd(float fraction) {
                if (snapshot != null && snapshot.durationFrames > 0) {
                    long target = Math.round(snapshot.durationFrames * (double) fraction);
                    listener.onSeekToFrame(target);
                }
            }
        });
        cockpit.addView(timeline, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout timeRow = new LinearLayout(context);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        timeRow.setPadding(UiUtil.dp(context, 6), 0, UiUtil.dp(context, 6), UiUtil.dp(context, 8));

        timeCurrent = new TextView(context);
        timeCurrent.setText("00:00.00");
        timeCurrent.setTextSize(12);
        timeCurrent.setFontFeatureSettings("tnum");
        timeRow.addView(timeCurrent);

        timeLoopBadge = new TextView(context);
        timeLoopBadge.setTextSize(12);
        timeLoopBadge.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        timeLoopBadge.setGravity(Gravity.CENTER);
        timeLoopBadge.setFontFeatureSettings("tnum");
        timeRow.addView(timeLoopBadge, new LinearLayout.LayoutParams(0, -2, 1f));

        timeDuration = new TextView(context);
        timeDuration.setText("00:00.00");
        timeDuration.setTextSize(12);
        timeDuration.setFontFeatureSettings("tnum");
        timeRow.addView(timeDuration);
        cockpit.addView(timeRow);

        // Transport row: Prev | Replay | Play/Pause Squircle | Loop | Next
        LinearLayout transportRow = new LinearLayout(context);
        transportRow.setOrientation(LinearLayout.HORIZONTAL);
        transportRow.setGravity(Gravity.CENTER);
        transportRow.setPadding(0, UiUtil.dp(context, 2), 0, UiUtil.dp(context, 14));

        prevTrackBtn = new ImageView(context);
        prevTrackBtn.setScaleType(ImageView.ScaleType.CENTER);
        prevTrackBtn.setImageResource(R.drawable.ic_skip_previous);
        prevTrackBtn.setContentDescription(context.getString(R.string.cd_prev_track));
        prevTrackBtn.setOnClickListener(v -> {
            if (!canSkipTracks) return;
            UiUtil.hapticTick(v);
            listener.onPrevTrackRequested();
        });
        UiUtil.attachSpringPress(prevTrackBtn);
        LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 44), UiUtil.dp(context, 44));
        prevLp.setMarginEnd(UiUtil.dp(context, 10));
        transportRow.addView(prevTrackBtn, prevLp);

        replayBtn = new ImageView(context);
        replayBtn.setScaleType(ImageView.ScaleType.CENTER);
        replayBtn.setImageResource(R.drawable.ic_replay);
        replayBtn.setContentDescription(context.getString(R.string.cd_replay));
        replayBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onReplayRequested();
        });
        UiUtil.attachSpringPress(replayBtn);
        LinearLayout.LayoutParams repLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 48), UiUtil.dp(context, 48));
        repLp.setMarginEnd(UiUtil.dp(context, 14));
        transportRow.addView(replayBtn, repLp);

        playPauseBtn = new ImageView(context);
        playPauseBtn.setScaleType(ImageView.ScaleType.CENTER);
        playPauseBtn.setImageResource(R.drawable.ic_play);
        playPauseBtn.setContentDescription(context.getString(R.string.cd_play_pause));
        playPauseBtn.setOnClickListener(v -> {
            UiUtil.hapticConfirm(v);
            listener.onPlayPauseRequested();
        });
        UiUtil.attachSpringPress(playPauseBtn);
        transportRow.addView(playPauseBtn, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 64), UiUtil.dp(context, 54)));

        loopBtn = new ImageView(context);
        loopBtn.setScaleType(ImageView.ScaleType.CENTER);
        loopBtn.setImageResource(R.drawable.ic_loop);
        loopBtn.setContentDescription(context.getString(R.string.cd_toggle_loop));
        loopBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onLoopButtonClicked();
        });
        UiUtil.attachSpringPress(loopBtn);
        LinearLayout.LayoutParams loopLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 48), UiUtil.dp(context, 48));
        loopLp.setMarginStart(UiUtil.dp(context, 14));
        transportRow.addView(loopBtn, loopLp);

        nextTrackBtn = new ImageView(context);
        nextTrackBtn.setScaleType(ImageView.ScaleType.CENTER);
        nextTrackBtn.setImageResource(R.drawable.ic_skip_next);
        nextTrackBtn.setContentDescription(context.getString(R.string.cd_next_track));
        nextTrackBtn.setOnClickListener(v -> {
            if (!canSkipTracks) return;
            UiUtil.hapticTick(v);
            listener.onNextTrackRequested();
        });
        UiUtil.attachSpringPress(nextTrackBtn);
        LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 44), UiUtil.dp(context, 44));
        nextLp.setMarginStart(UiUtil.dp(context, 10));
        transportRow.addView(nextTrackBtn, nextLp);
        cockpit.addView(transportRow);

        // Studio pills row: Pitch/Speed | Original/Accompaniment | AB Fine-tune
        LinearLayout studioRow = new LinearLayout(context);
        studioRow.setOrientation(LinearLayout.HORIZONTAL);
        studioRow.setGravity(Gravity.CENTER_VERTICAL);

        pitchSpeedPill = new TextView(context);
        pitchSpeedPill.setText("+0 · 1.00×");
        pitchSpeedPill.setTextSize(13);
        pitchSpeedPill.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        pitchSpeedPill.setGravity(Gravity.CENTER);
        pitchSpeedPill.setSingleLine(true);
        pitchSpeedPill.setEllipsize(TextUtils.TruncateAt.END);
        pitchSpeedPill.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 10),
                UiUtil.dp(context, 12), UiUtil.dp(context, 10));
        pitchSpeedPill.setContentDescription(context.getString(R.string.cd_pitch_speed));
        pitchSpeedPill.setOnClickListener(v -> listener.onOpenPitchSpeedSheet());
        UiUtil.attachSpringPress(pitchSpeedPill);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 40), 1f);
        psLp.setMarginEnd(UiUtil.dp(context, 8));
        studioRow.addView(pitchSpeedPill, psLp);

        vocalMixPill = new VocalMixPillView(context);
        vocalMixPill.setVisibility(View.GONE);
        vocalMixPill.setListener(new VocalMixPillView.Listener() {
            @Override public void onQuickCycle() {
                listener.onQuickCycleVocalMix();
            }

            @Override public void onOpenMixSheet() {
                listener.onOpenVocalMixSheet();
            }
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 124), UiUtil.dp(context, 40));
        segLp.setMarginEnd(UiUtil.dp(context, 8));
        studioRow.addView(vocalMixPill, segLp);

        accompProgressPill = new TextView(context);
        accompProgressPill.setTextSize(12);
        accompProgressPill.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        accompProgressPill.setGravity(Gravity.CENTER);
        accompProgressPill.setSingleLine(true);
        accompProgressPill.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 10),
                UiUtil.dp(context, 12), UiUtil.dp(context, 10));
        accompProgressPill.setVisibility(View.GONE);
        accompProgressPill.setOnClickListener(v -> listener.onOpenAccompanimentSettings());
        UiUtil.attachSpringPress(accompProgressPill);
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(-2, UiUtil.dp(context, 40));
        apLp.setMarginEnd(UiUtil.dp(context, 8));
        studioRow.addView(accompProgressPill, apLp);

        loopSheetPill = new TextView(context);
        loopSheetPill.setText(R.string.practice_loop_button);
        loopSheetPill.setTextSize(13);
        loopSheetPill.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        loopSheetPill.setGravity(Gravity.CENTER);
        loopSheetPill.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 10),
                UiUtil.dp(context, 14), UiUtil.dp(context, 10));
        loopSheetPill.setContentDescription(context.getString(R.string.cd_loop_sheet));
        loopSheetPill.setOnClickListener(v -> listener.onOpenLoopSheet());
        UiUtil.attachSpringPress(loopSheetPill);
        studioRow.addView(loopSheetPill, new LinearLayout.LayoutParams(-2, UiUtil.dp(context, 40)));

        cockpit.addView(studioRow);
        root.addView(cockpit);
    }

    public View getView() {
        return root;
    }

    public boolean isVisible() {
        return root.getVisibility() == View.VISIBLE;
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void show(boolean animate) {
        if (root.getVisibility() == View.VISIBLE && root.getTranslationY() == 0f && root.getAlpha() == 1f) return;
        root.animate().cancel();
        if (!animate || !UiUtil.animationsEnabled()) {
            root.setTranslationY(0f);
            root.setAlpha(1f);
            root.setVisibility(View.VISIBLE);
            return;
        }
        root.setTranslationY(UiUtil.dpf(context, 48f));
        root.setAlpha(0f);
        root.setVisibility(View.VISIBLE);
        root.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220)
                .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                .withLayer()
                .start();
    }

    public void hide(boolean animate) {
        if (root.getVisibility() != View.VISIBLE) return;
        exitSelectionMode();
        root.animate().cancel();
        if (!animate || !UiUtil.animationsEnabled()) {
            root.setVisibility(View.GONE);
            root.setTranslationY(0f);
            root.setAlpha(1f);
            return;
        }
        root.animate()
                .translationY(UiUtil.dpf(context, 40f))
                .alpha(0f)
                .setDuration(170)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .withLayer()
                .withEndAction(() -> {
                    root.setVisibility(View.GONE);
                    root.setTranslationY(0f);
                    root.setAlpha(1f);
                })
                .start();
    }

    public void prepareForTrackSwitch(TrackEntity track, PracticeStateEntity state,
                                      boolean hasAccompaniment, long previewPositionFrames) {
        this.snapshot = null;
        setTrack(track);
        lyricLines.clear();
        currentLyricIndex = -1;
        exitSelectionMode();
        lyricsAdapter.setData(null, null, null, lastRomajiShown);
        lyricsRecycler.setVisibility(View.INVISIBLE);
        noLyricsBox.setVisibility(View.GONE);
        romajiBtn.setVisibility(View.GONE);
        backToCurrentBtn.setVisibility(View.GONE);

        if (track != null && state != null) {
            long posFrames = Math.max(0L, previewPositionFrames);
            long durFrames = Math.max(0L, track.durationFrames);
            int rate = track.sampleRate > 0 ? track.sampleRate : 44_100;
            timeline.setEnabled(durFrames > 0);
            timeline.setProgressFraction(durFrames > 0 ? Math.min(1f, posFrames / (float) durFrames) : 0f);
            timeCurrent.setText(UiUtil.formatTimeExact(posFrames, rate));
            timeDuration.setText(UiUtil.formatTimeExact(durFrames, rate));
            pitchSpeedPill.setText(UiUtil.formatSemitonesShort(state.semitones)
                    + " · " + String.format(Locale.US, "%.2f×", state.speed));
            if (palette != null) {
                boolean changed = Math.rint(state.semitones) != 0 || Math.abs(state.speed - 1.0) >= 0.005;
                pitchSpeedPill.setTextColor(changed ? palette.primary : palette.ink);
                pitchSpeedPill.setBackground(UiUtil.rippleRounded(
                        context, changed ? palette.surfaceAccentTint : palette.surfaceVariant, palette.ripple, 20f));
                UiUtil.tintIcon(playPauseBtn, R.drawable.ic_play, palette.onPrimary);
            }
            vocalMixPill.setVisibility(View.VISIBLE);
            vocalMixPill.setState(
                    VocalMixHelper.vocalPercentFromMix((float) state.accompanimentMix),
                    state.vocalSolo,
                    hasAccompaniment);
            lastGeneratingPercent = -1;
            accompProgressPill.setVisibility(View.GONE);
            boolean validBounds = state.loopStartFrame >= 0 && state.loopEndFrame > state.loopStartFrame;
            loopA = validBounds ? state.loopStartFrame : -1;
            loopB = validBounds ? state.loopEndFrame : -1;
            if (durFrames > 0 && loopA >= 0 && loopB > loopA) {
                timeline.setLoopBounds(loopA / (float) durFrames, loopB / (float) durFrames, state.loopEnabled);
                timeLoopBadge.setText(state.loopEnabled ? "A–B" : context.getString(R.string.practice_loop_set_badge));
            } else {
                timeline.setLoopBounds(-1f, -1f, false);
                timeLoopBadge.setText("");
            }
        }
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        root.setBackgroundColor(palette.bg);
        UiUtil.tintIcon(collapseBtn, R.drawable.ic_chevron_down, palette.ink);
        collapseBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 22f));
        titleView.setTextColor(palette.ink);
        artistView.setTextColor(palette.inkSecondary);
        UiUtil.tintIcon(moreBtn, R.drawable.ic_more, palette.ink);
        moreBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 22f));

        styleEndModeButton();
        styleRomajiButton();

        selectionBanner.setBackground(UiUtil.rounded(context, palette.surfaceAccentTint, 16f));
        selectionLabel.setTextColor(palette.ink);
        selectionApplyBtn.setTextColor(palette.onPrimary);
        selectionApplyBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 14f));
        selectionCancelBtn.setTextColor(palette.inkSecondary);

        GradientDrawable topGrad = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{palette.bg, palette.withAlpha(palette.bg, 0)});
        topFade.setBackground(topGrad);

        GradientDrawable botGrad = new GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{palette.bg, palette.withAlpha(palette.bg, 0)});
        bottomFade.setBackground(botGrad);

        UiUtil.tintIcon(noLyricsIcon, R.drawable.ic_lyrics, palette.primary);
        noLyricsTitle.setTextColor(palette.ink);
        noLyricsDesc.setTextColor(palette.inkSecondary);
        importLyricsBtn.setTextColor(palette.onPrimary);
        importLyricsBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 22f));

        backToCurrentBtn.setTextColor(palette.primary);
        backToCurrentBtn.setBackground(UiUtil.rippleStroke(
                context, palette.surfaceElevated, palette.outlineSubtle, 1f, palette.ripple, 16f));

        statusPill.setTextColor(palette.ink);
        statusPill.setBackground(UiUtil.roundedStroke(
                context, palette.surfaceElevated, palette.outlineSubtle, 1f, 18f));

        timeline.applyTheme(palette);
        timeCurrent.setTextColor(palette.inkMuted);
        timeDuration.setTextColor(palette.inkMuted);
        timeLoopBadge.setTextColor(palette.primary);

        UiUtil.tintIcon(prevTrackBtn, R.drawable.ic_skip_previous, palette.ink);
        prevTrackBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 22f));
        prevTrackBtn.setAlpha(canSkipTracks ? 1f : 0.38f);
        prevTrackBtn.setEnabled(canSkipTracks);

        UiUtil.tintIcon(replayBtn, R.drawable.ic_replay, palette.ink);
        replayBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 24f));

        playPauseBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 22f));
        boolean playing = snapshot != null && snapshot.isPlayingIntent();
        UiUtil.tintIcon(playPauseBtn, playing ? R.drawable.ic_pause : R.drawable.ic_play, palette.onPrimary);

        styleLoopToggleButton();

        UiUtil.tintIcon(nextTrackBtn, R.drawable.ic_skip_next, palette.ink);
        nextTrackBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 22f));
        nextTrackBtn.setAlpha(canSkipTracks ? 1f : 0.38f);
        nextTrackBtn.setEnabled(canSkipTracks);
        stylePitchSpeedPill();
        vocalMixPill.applyTheme(palette);
        accompProgressPill.setTextColor(palette.inkSecondary);
        accompProgressPill.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 20f));
        loopSheetPill.setTextColor(palette.ink);
        loopSheetPill.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 20f));

        lyricsAdapter.applyTheme(palette);
    }

    public void setTrack(TrackEntity track) {
        this.currentTrack = track;
        titleView.setText(track == null ? context.getString(R.string.practice_title_default) : track.title);
        String artist = track == null || track.artist == null ? "" : track.artist;
        artistView.setText(artist);
        artistView.setVisibility(artist.isBlank() ? View.GONE : View.VISIBLE);
    }

    public void setLyrics(LyricsEntity lyrics, boolean showRomaji) {
        setLyrics(lyrics, null, showRomaji);
    }

    public void setLyrics(LyricsEntity lyrics, RomajiTextHelper.Assets preloadedAssets, boolean showRomaji) {
        this.currentLyrics = lyrics;
        lyricLines.clear();
        currentLyricIndex = -1;
        exitSelectionMode();

        if (lyrics == null) {
            lyricsAdapter.setData(null, null, null, showRomaji);
            lyricsRecycler.setVisibility(View.GONE);
            noLyricsBox.setVisibility(View.VISIBLE);
            romajiBtn.setVisibility(View.GONE);
            return;
        }

        List<LrcParser.Line> parsed = LrcParser.parseStored(lyrics);
        lyricLines.addAll(parsed);

        if (lyricLines.isEmpty()) {
            List<String> plain = new ArrayList<>();
            for (String raw : lyrics.rawText.replace("\uFEFF", "").split("\\r?\\n")) {
                String value = raw.trim();
                if (!value.isEmpty() && !value.startsWith("{")) plain.add(value);
            }
            RomajiTextHelper.Assets assets = preloadedAssets != null
                    ? preloadedAssets
                    : RomajiTextHelper.loadForPlain(context, currentTrack, plain);
            lyricsAdapter.setData(null, plain, assets, showRomaji);
            romajiBtn.setVisibility(assets.available ? View.VISIBLE : View.GONE);
            styleRomajiButton(showRomaji);
        } else {
            RomajiTextHelper.Assets assets = preloadedAssets != null
                    ? preloadedAssets
                    : RomajiTextHelper.load(context, currentTrack, lyricLines);
            lyricsAdapter.setData(lyricLines, null, assets, showRomaji);
            romajiBtn.setVisibility(assets.available ? View.VISIBLE : View.GONE);
            styleRomajiButton(showRomaji);
        }
        lyricsRecycler.setVisibility(View.VISIBLE);
        noLyricsBox.setVisibility(View.GONE);
        updateLyricHighlight(false);
    }

    public void updateRomajiToggle(boolean showRomaji) {
        lyricsAdapter.setShowRomaji(showRomaji);
        styleRomajiButton(showRomaji);
    }

    public void setLoopBounds(long loopA, long loopB) {
        this.loopA = loopA;
        this.loopB = loopB;
        refreshTimelineAndLoopUi();
    }

    public void updateState(PlaybackController.StateSnapshot snapshot, boolean hasAccompaniment,
                            int generatingPercent) {
        this.snapshot = snapshot;
        if (snapshot == null) return;

        boolean playing = snapshot.isPlayingIntent();
        if (palette != null) {
            UiUtil.tintIcon(playPauseBtn, playing ? R.drawable.ic_pause : R.drawable.ic_play, palette.onPrimary);
        }

        timeline.setEnabled(snapshot.durationFrames > 0);
        if (snapshot.durationFrames > 0 && !timeline.isScrubbing()) {
            float frac = Math.min(1f, Math.max(0f, snapshot.positionFrames / (float) snapshot.durationFrames));
            timeline.setProgressFraction(frac);
        }
        if (!timeline.isScrubbing()) {
            timeCurrent.setText(UiUtil.formatTimeExact(snapshot.positionFrames, snapshot.sampleRate));
        }
        timeDuration.setText(UiUtil.formatTimeExact(snapshot.durationFrames, snapshot.sampleRate));

        pitchSpeedPill.setText(UiUtil.formatSemitonesShort(snapshot.semitones)
                + " · " + String.format(Locale.US, "%.2f×", snapshot.speed));
        stylePitchSpeedPill();

        lastGeneratingPercent = hasAccompaniment ? -1 : generatingPercent;
        vocalMixPill.setVisibility(View.VISIBLE);
        vocalMixPill.setState(snapshot.vocalPercent(), snapshot.vocalSolo, hasAccompaniment);
        accompProgressPill.setVisibility(View.GONE);

        refreshTimelineAndLoopUi();
        updateLyricHighlight(true);
    }

    public void setCanSkipTracks(boolean canSkip) {
        if (this.canSkipTracks == canSkip) return;
        this.canSkipTracks = canSkip;
        prevTrackBtn.setEnabled(canSkip);
        nextTrackBtn.setEnabled(canSkip);
        prevTrackBtn.setAlpha(canSkip ? 1f : 0.38f);
        nextTrackBtn.setAlpha(canSkip ? 1f : 0.38f);
    }

    public void setPlaybackEndMode(PlaybackEndMode mode) {
        this.playbackEndMode = mode == null ? PlaybackEndMode.STOP : mode;
        styleEndModeButton();
    }

    private void styleEndModeButton() {
        endModeBtn.setContentDescription(context.getString(
                R.string.cd_playback_end_mode, context.getString(playbackEndMode.labelRes)));
        if (palette == null) return;
        boolean highlighted = playbackEndMode != PlaybackEndMode.STOP;
        UiUtil.tintIcon(endModeBtn, playbackEndMode.iconRes, highlighted ? palette.primary : palette.inkSecondary);
        endModeBtn.setBackground(UiUtil.rippleRounded(
                context, highlighted ? palette.surfaceAccentTint : palette.surfaceVariant, palette.ripple, 18f));
    }

    public void showToastPill(String text, boolean isError) {
        if (text == null || text.isBlank()) return;
        main.removeCallbacks(hideStatusPill);
        statusPill.animate().cancel();
        statusPill.setText(text);
        if (palette != null) {
            statusPill.setTextColor(isError ? palette.danger : palette.ink);
            statusPill.setBackground(UiUtil.roundedStroke(
                    context,
                    isError ? palette.dangerTint : palette.surfaceElevated,
                    isError ? palette.danger : palette.outlineSubtle,
                    1f, 18f));
        }
        statusPill.setAlpha(1f);
        statusPill.setVisibility(View.VISIBLE);
        long delay = isError ? 3500L : 1700L;
        statusPinnedUntil = SystemClock.elapsedRealtime() + delay - 50L;
        main.postDelayed(hideStatusPill, delay);
    }

    public int getCurrentOrBestLyricIndex() {
        if (currentLyricIndex >= 0 && currentLyricIndex < lyricLines.size()) return currentLyricIndex;
        if (snapshot == null || lyricLines.isEmpty()) return -1;
        long posMs = snapshot.positionFrames * 1000L / Math.max(1, snapshot.sampleRate);
        return findLyricIndex(posMs);
    }

    public void enterSelectionFromCurrentOrIndex(int index) {
        if (lyricLines.isEmpty()) {
            showToastPill(context.getString(R.string.practice_no_timed_lyrics), true);
            return;
        }
        int safe = index >= 0 && index < lyricLines.size() ? index : 0;
        enterOrExtendSelectionMode(safe);
    }

    private void enterOrExtendSelectionMode(int index) {
        if (index < 0 || index >= lyricLines.size()) return;
        if (!selectionMode) {
            selectionMode = true;
            selectionAnchor = index;
            selectionStart = index;
            selectionEnd = index;
        } else {
            updateSelectionRange(index);
            return;
        }
        selectionBanner.setVisibility(View.VISIBLE);
        lyricsAdapter.setSelectionRange(selectionStart, selectionEnd);
        updateSelectionBannerText();
    }

    private void updateSelectionRange(int index) {
        if (index < 0 || index >= lyricLines.size()) return;
        if (selectionAnchor < 0) selectionAnchor = index;
        selectionStart = Math.min(selectionAnchor, index);
        selectionEnd = Math.max(selectionAnchor, index);
        lyricsAdapter.setSelectionRange(selectionStart, selectionEnd);
        updateSelectionBannerText();
    }

    private void exitSelectionMode() {
        if (!selectionMode) return;
        selectionMode = false;
        selectionAnchor = -1;
        selectionStart = -1;
        selectionEnd = -1;
        selectionBanner.setVisibility(View.GONE);
        lyricsAdapter.setSelectionRange(-1, -1);
    }

    private void updateSelectionBannerText() {
        if (selectionStart < 0 || selectionEnd < selectionStart || selectionEnd >= lyricLines.size()) return;
        int count = selectionEnd - selectionStart + 1;
        long startMs = lyricLines.get(selectionStart).timeMs;
        long endMs = selectionEnd + 1 < lyricLines.size()
                ? lyricLines.get(selectionEnd + 1).timeMs
                : (snapshot == null ? startMs : snapshot.durationFrames * 1000L / Math.max(1, snapshot.sampleRate));
        selectionLabel.setText(context.getString(R.string.practice_selection_hint_range,
                count, UiUtil.formatMillisExact(startMs), UiUtil.formatMillisExact(endMs)));
    }

    private void applyInlineSelection() {
        if (snapshot == null || selectionStart < 0 || selectionEnd < selectionStart
                || selectionEnd >= lyricLines.size()) {
            exitSelectionMode();
            return;
        }
        long startFrame = Math.round(lyricLines.get(selectionStart).timeMs * snapshot.sampleRate / 1000.0);
        long endFrame = selectionEnd + 1 < lyricLines.size()
                ? Math.round(lyricLines.get(selectionEnd + 1).timeMs * snapshot.sampleRate / 1000.0)
                : snapshot.durationFrames;
        if (endFrame - startFrame < Math.round(0.5 * snapshot.sampleRate)) {
            showToastPill(context.getString(R.string.practice_selection_too_short), true);
            return;
        }
        exitSelectionMode();
        listener.onApplyLineRangeLoop(startFrame, endFrame);
    }

    private void seekToLyricIndex(int index) {
        if (snapshot == null || index < 0 || index >= lyricLines.size()) return;
        long frame = Math.round(lyricLines.get(index).timeMs * snapshot.sampleRate / 1000.0);
        listener.onSeekToFrame(frame);
    }

    private void updateLyricHighlight(boolean smoothScroll) {
        if (snapshot == null || lyricLines.isEmpty()) return;
        long posMs = snapshot.positionFrames * 1000L / Math.max(1, snapshot.sampleRate);
        int idx = findLyricIndex(posMs);
        if (idx == currentLyricIndex) return;
        currentLyricIndex = idx;
        lyricsAdapter.setCurrentIndex(idx);
        if (!userScrollingLyrics) {
            if (idx >= 0) {
                scrollToCurrentLyric(smoothScroll);
            } else {
                lyricsLayoutManager.scrollToPositionWithOffset(0, 0);
            }
        }
    }

    private void scrollToCurrentLyric(boolean smooth) {
        if (currentLyricIndex < 0 || currentLyricIndex >= lyricsAdapter.getItemCount()) return;
        int targetPos = currentLyricIndex;
        int offset = Math.max(0, (int) (lyricsRecycler.getHeight() * 0.34f));
        if (!smooth || !UiUtil.animationsEnabled() || lyricsRecycler.getHeight() == 0) {
            lyricsLayoutManager.scrollToPositionWithOffset(targetPos, offset);
            return;
        }
        int firstVisible = lyricsLayoutManager.findFirstVisibleItemPosition();
        int lastVisible = lyricsLayoutManager.findLastVisibleItemPosition();
        if (firstVisible == RecyclerView.NO_POSITION) {
            lyricsLayoutManager.scrollToPositionWithOffset(targetPos, offset);
            return;
        }
        int midVisible = (firstVisible + lastVisible) / 2;
        if (Math.abs(targetPos - midVisible) > 12) {
            int prePos = targetPos > midVisible
                    ? Math.max(0, targetPos - 4)
                    : Math.min(lyricsAdapter.getItemCount() - 1, targetPos + 4);
            lyricsLayoutManager.scrollToPositionWithOffset(prePos, offset);
        }
        RecyclerView.SmoothScroller scroller = new LinearSmoothScroller(context) {
            @Override public int calculateDtToFit(int viewStart, int viewEnd,
                                                  int boxStart, int boxEnd, int snapPreference) {
                return (boxStart + offset) - viewStart;
            }

            @Override protected float calculateSpeedPerPixel(android.util.DisplayMetrics dm) {
                return 115f / dm.densityDpi;
            }
        };
        scroller.setTargetPosition(targetPos);
        lyricsLayoutManager.startSmoothScroll(scroller);
    }

    private int findLyricIndex(long positionMs) {
        int low = 0;
        int high = lyricLines.size() - 1;
        int found = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (lyricLines.get(mid).timeMs <= positionMs) {
                found = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return found;
    }

    private void refreshTimelineAndLoopUi() {
        if (snapshot != null && snapshot.durationFrames > 0 && loopA >= 0 && loopB > loopA) {
            float af = loopA / (float) snapshot.durationFrames;
            float bf = loopB / (float) snapshot.durationFrames;
            timeline.setLoopBounds(af, bf, snapshot.loopEnabled);

            long rate = Math.max(1, snapshot.sampleRate);
            long startMs = Math.round(loopA * 1000.0 / rate);
            long endMs = Math.round(loopB * 1000.0 / rate);
            lyricsAdapter.setActiveLoopMs(startMs, endMs, snapshot.loopEnabled);

            if (snapshot.loopEnabled) {
                String roundsText = snapshot.targetRounds == 0
                        ? "∞" : snapshot.completedRounds + "/" + snapshot.targetRounds;
                timeLoopBadge.setText("A–B · " + roundsText);
            } else {
                timeLoopBadge.setText(R.string.practice_loop_set_badge);
            }
        } else {
            timeline.setLoopBounds(-1f, -1f, false);
            lyricsAdapter.setActiveLoopMs(-1, -1, false);
            if (lastGeneratingPercent >= 0 && lastGeneratingPercent < 100) {
                timeLoopBadge.setText(context.getString(R.string.practice_accomp_generating_short, lastGeneratingPercent));
            } else {
                timeLoopBadge.setText("");
            }
        }
        styleLoopToggleButton();
    }

    private void styleLoopToggleButton() {
        if (palette == null) return;
        boolean enabled = snapshot != null && snapshot.loopEnabled;
        UiUtil.tintIcon(loopBtn, R.drawable.ic_loop, enabled ? palette.onPrimary : palette.ink);
        loopBtn.setBackground(UiUtil.rippleRounded(
                context, enabled ? palette.primary : palette.surfaceVariant, palette.ripple, 24f));
    }

    private int lastPitchSpeedState = -1;
    private ThemePalette lastPitchPalette;

    private void stylePitchSpeedPill() {
        if (palette == null) return;
        boolean changed = snapshot != null && (Math.rint(snapshot.semitones) != 0
                || Math.abs(snapshot.speed - 1.0) >= 0.005);
        int nextState = changed ? 1 : 0;
        if (lastPitchSpeedState == nextState && lastPitchPalette == palette) return;
        lastPitchSpeedState = nextState;
        lastPitchPalette = palette;
        pitchSpeedPill.setTextColor(changed ? palette.primary : palette.ink);
        pitchSpeedPill.setBackground(UiUtil.rippleRounded(
                context, changed ? palette.surfaceAccentTint : palette.surfaceVariant, palette.ripple, 20f));
    }

    private boolean lastRomajiShown = true;

    private void styleRomajiButton() {
        styleRomajiButton(lastRomajiShown);
    }

    private void styleRomajiButton(boolean shown) {
        lastRomajiShown = shown;
        if (palette == null) return;
        romajiBtn.setTextColor(shown ? palette.primary : palette.inkSecondary);
        romajiBtn.setBackground(UiUtil.rippleRounded(
                context, shown ? palette.surfaceAccentTint : palette.surfaceVariant, palette.ripple, 17f));
    }
}

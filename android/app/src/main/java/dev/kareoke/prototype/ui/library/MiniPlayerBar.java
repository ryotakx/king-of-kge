package dev.kareoke.prototype.ui.library;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.kareoke.prototype.PlaybackController;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.TrackEntity;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.practice.VocalMixHelper;
import dev.kareoke.prototype.ui.widgets.WaveformBarsView;

/**
 * Floating mini player card docked above the navigation bar on Library/Settings tabs.
 */
public final class MiniPlayerBar {
    public interface Listener {
        void onExpandPractice();
        void onTogglePlayPause();
    }

    private final Context context;
    private final LinearLayout card;
    private final WaveformBarsView waveform;
    private final TextView titleView;
    private final TextView subtitleView;
    private final ImageView playPauseBtn;

    private ThemePalette palette;
    private boolean playing = false;

    public MiniPlayerBar(Context context, Listener listener) {
        this.context = context;
        card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 10),
                UiUtil.dp(context, 10), UiUtil.dp(context, 10));
        card.setElevation(UiUtil.dpf(context, 4f));
        card.setVisibility(View.GONE);
        card.setOnClickListener(v -> listener.onExpandPractice());
        UiUtil.attachSpringPress(card);

        waveform = new WaveformBarsView(context);
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 20), UiUtil.dp(context, 18));
        waveLp.setMarginEnd(UiUtil.dp(context, 12));
        card.addView(waveform, waveLp);

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(context);
        titleView.setTextSize(15);
        titleView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(titleView);

        subtitleView = new TextView(context);
        subtitleView.setTextSize(12);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(subtitleView);
        card.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        playPauseBtn = new ImageView(context);
        playPauseBtn.setScaleType(ImageView.ScaleType.CENTER);
        playPauseBtn.setContentDescription(context.getString(R.string.cd_play_pause));
        playPauseBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onTogglePlayPause();
        });
        UiUtil.attachSpringPress(playPauseBtn);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 42), UiUtil.dp(context, 42));
        btnLp.setMarginStart(UiUtil.dp(context, 10));
        card.addView(playPauseBtn, btnLp);
    }

    public View getView() {
        return card;
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        card.setBackground(UiUtil.rippleStroke(
                context, palette.surfaceElevated, palette.outlineSubtle, 1f, palette.ripple, 20f));
        waveform.setColor(palette.primary);
        titleView.setTextColor(palette.ink);
        subtitleView.setTextColor(palette.inkSecondary);
        playPauseBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 21f));
        UiUtil.tintIcon(playPauseBtn, playing ? R.drawable.ic_pause : R.drawable.ic_play, palette.onPrimary);
    }

    public void update(TrackEntity track, PlaybackController.StateSnapshot snapshot) {
        if (track == null) {
            card.setVisibility(View.GONE);
            waveform.setPlaying(false);
            return;
        }
        card.setVisibility(View.VISIBLE);
        titleView.setText(track.title);

        boolean isPlaying = snapshot != null && snapshot.isPlayingIntent();
        playing = isPlaying;
        waveform.setPlaying(isPlaying);

        StringBuilder sub = new StringBuilder();
        boolean hasArtist = track.artist != null && !track.artist.isBlank();
        if (hasArtist) {
            sub.append(track.artist);
        }
        if (snapshot != null && snapshot.durationFrames > 0) {
            String tuned = UiUtil.formatTrackBadgeSummary(context, snapshot.semitones, snapshot.speed);
            if (!tuned.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(tuned);
            } else if (!hasArtist) {
                sub.append(context.getString(R.string.mini_player_default_sub));
            }
            String mixBadge = VocalMixHelper.miniPlayerBadge(context, snapshot.vocalPercent(), snapshot.vocalSolo);
            if (!mixBadge.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(mixBadge);
            }
            if (snapshot.loopEnabled) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(context.getString(R.string.mini_player_looping));
            }
        } else if (!hasArtist) {
            sub.append(context.getString(R.string.mini_player_tap_continue));
        }
        subtitleView.setText(sub.toString());
        card.setContentDescription(context.getString(R.string.mini_player_cd, track.title));

        if (palette != null) {
            UiUtil.tintIcon(playPauseBtn,
                    playing ? R.drawable.ic_pause : R.drawable.ic_play, palette.onPrimary);
        }
    }
}

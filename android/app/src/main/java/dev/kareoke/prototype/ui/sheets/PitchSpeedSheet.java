package dev.kareoke.prototype.ui.sheets;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.slider.Slider;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import java.util.Locale;

/**
 * Real-time non-blocking pitch and speed bottom sheet. Every adjustment takes effect immediately.
 */
public final class PitchSpeedSheet {
    public interface Listener {
        void onParametersChanged(int semitones, double speed);
        void onTogglePlayPause();
    }

    private static final double[] SPEED_PRESETS = {0.66, 0.73, 0.82, 0.90, 1.00};

    private int semitones;
    private double speed;
    private boolean playing;
    private long lastSliderDispatchMs = 0L;

    private final TextView pitchValueView;
    private final TextView speedValueView;
    private final Slider speedSlider;
    private final ImageView miniPlayBtn;
    private final TextView minusPitchBtn;
    private final TextView plusPitchBtn;
    private final TextView[] presetViews = new TextView[SPEED_PRESETS.length];
    private final ThemePalette palette;
    private final Context context;
    private final Listener listener;
    private final BottomSheetDialog dialog;

    private PitchSpeedSheet(Context context, ThemePalette palette,
                            int initialSemitones, double initialSpeed, boolean playing,
                            Listener listener) {
        this.context = context;
        this.palette = palette;
        this.semitones = Math.max(-6, Math.min(6, initialSemitones));
        this.speed = Math.max(0.50, Math.min(1.25, Math.round(initialSpeed * 100.0) / 100.0));
        this.playing = playing;
        this.listener = listener;

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(context, 16));

        TextView title = new TextView(context);
        title.setText(R.string.pitch_speed_sheet_title);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        miniPlayBtn = new ImageView(context);
        miniPlayBtn.setScaleType(ImageView.ScaleType.CENTER);
        miniPlayBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 18f));
        miniPlayBtn.setContentDescription(context.getString(R.string.cd_play_pause));
        miniPlayBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onTogglePlayPause();
        });
        UiUtil.attachSpringPress(miniPlayBtn);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 36), UiUtil.dp(context, 36));
        playLp.setMarginEnd(UiUtil.dp(context, 8));
        header.addView(miniPlayBtn, playLp);

        TextView resetAll = new TextView(context);
        resetAll.setText(R.string.action_reset);
        resetAll.setTextSize(13);
        resetAll.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        resetAll.setTextColor(palette.primary);
        resetAll.setBackground(UiUtil.rippleRounded(context, palette.surfaceAccentTint, palette.ripple, 14f));
        resetAll.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 7),
                UiUtil.dp(context, 12), UiUtil.dp(context, 7));
        resetAll.setOnClickListener(v -> {
            UiUtil.hapticConfirm(v);
            this.semitones = 0;
            this.speed = 1.00;
            syncUi(true);
            dispatchNow();
        });
        header.addView(resetAll);
        body.addView(header);

        // Pitch block
        LinearLayout pitchCard = new LinearLayout(context);
        pitchCard.setOrientation(LinearLayout.VERTICAL);
        pitchCard.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 20f));
        pitchCard.setPadding(UiUtil.dp(context, 16), UiUtil.dp(context, 14),
                UiUtil.dp(context, 16), UiUtil.dp(context, 14));

        LinearLayout pitchLabelRow = new LinearLayout(context);
        pitchLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        pitchLabelRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView pitchLabel = new TextView(context);
        pitchLabel.setText(R.string.pitch_section_label);
        pitchLabel.setTextSize(13.5f);
        pitchLabel.setTextColor(palette.inkSecondary);
        pitchLabelRow.addView(pitchLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        pitchValueView = new TextView(context);
        pitchValueView.setTextSize(17);
        pitchValueView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        pitchValueView.setFontFeatureSettings("tnum");
        pitchLabelRow.addView(pitchValueView);
        pitchCard.addView(pitchLabelRow);

        LinearLayout pitchControls = new LinearLayout(context);
        pitchControls.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(-1, -2);
        pcLp.topMargin = UiUtil.dp(context, 12);

        minusPitchBtn = pillButton(context.getString(R.string.pitch_step_minus), false);
        minusPitchBtn.setOnClickListener(v -> stepPitch(-1, v));
        TextView zeroPitch = pillButton(context.getString(R.string.pitch_original), false);
        zeroPitch.setOnClickListener(v -> {
            this.semitones = 0;
            UiUtil.hapticConfirm(v);
            syncUi(false);
            dispatchNow();
        });
        plusPitchBtn = pillButton(context.getString(R.string.pitch_step_plus), false);
        plusPitchBtn.setOnClickListener(v -> stepPitch(1, v));

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 44), 1f);
        b1.setMarginEnd(UiUtil.dp(context, 8));
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 44), 0.9f);
        b2.setMarginEnd(UiUtil.dp(context, 8));
        LinearLayout.LayoutParams b3 = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 44), 1f);
        pitchControls.addView(minusPitchBtn, b1);
        pitchControls.addView(zeroPitch, b2);
        pitchControls.addView(plusPitchBtn, b3);
        pitchCard.addView(pitchControls, pcLp);
        body.addView(pitchCard);

        // Speed block
        LinearLayout speedCard = new LinearLayout(context);
        speedCard.setOrientation(LinearLayout.VERTICAL);
        speedCard.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 20f));
        speedCard.setPadding(UiUtil.dp(context, 16), UiUtil.dp(context, 14),
                UiUtil.dp(context, 16), UiUtil.dp(context, 14));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, -2);
        scLp.topMargin = UiUtil.dp(context, 12);

        LinearLayout speedLabelRow = new LinearLayout(context);
        speedLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        speedLabelRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView speedLabel = new TextView(context);
        speedLabel.setText(R.string.speed_section_label);
        speedLabel.setTextSize(13.5f);
        speedLabel.setTextColor(palette.inkSecondary);
        speedLabelRow.addView(speedLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        speedValueView = new TextView(context);
        speedValueView.setTextSize(17);
        speedValueView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        speedValueView.setFontFeatureSettings("tnum");
        speedLabelRow.addView(speedValueView);
        speedCard.addView(speedLabelRow);

        speedSlider = new Slider(context);
        speedSlider.setValueFrom(0.50f);
        speedSlider.setValueTo(1.25f);
        speedSlider.setStepSize(0.01f);
        speedSlider.setTickVisible(false);
        speedSlider.setTrackHeight(UiUtil.dp(context, 6));
        speedSlider.setThumbRadius(UiUtil.dp(context, 9));
        speedSlider.setTrackActiveTintList(ColorStateList.valueOf(palette.primary));
        speedSlider.setTrackInactiveTintList(ColorStateList.valueOf(palette.outlineSubtle));
        speedSlider.setThumbTintList(ColorStateList.valueOf(palette.primary));
        speedSlider.setHaloTintList(ColorStateList.valueOf(palette.withAlpha(palette.primary, 40)));
        speedSlider.setContentDescription(context.getString(R.string.speed_slider_cd));
        speedSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser) return;
            this.speed = Math.round(value * 100.0) / 100.0;
            syncUi(false);
            long now = SystemClock.elapsedRealtime();
            if (now - lastSliderDispatchMs >= 75L) {
                lastSliderDispatchMs = now;
                dispatchNow();
            }
        });
        speedSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override public void onStartTrackingTouch(Slider slider) {}
            @Override public void onStopTrackingTouch(Slider slider) {
                PitchSpeedSheet.this.speed = Math.round(slider.getValue() * 100.0) / 100.0;
                syncUi(false);
                dispatchNow();
            }
        });
        speedCard.addView(speedSlider);

        LinearLayout presetsRow = new LinearLayout(context);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < SPEED_PRESETS.length; i++) {
            double preset = SPEED_PRESETS[i];
            TextView chip = pillButton(String.format(Locale.US, "%.2f×", preset), true);
            chip.setTextSize(12.5f);
            chip.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                this.speed = preset;
                syncUi(true);
                dispatchNow();
            });
            presetViews[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 36), 1f);
            if (i < SPEED_PRESETS.length - 1) lp.setMarginEnd(UiUtil.dp(context, 6));
            presetsRow.addView(chip, lp);
        }
        speedCard.addView(presetsRow);
        body.addView(speedCard, scLp);

        dialog = BottomSheetHelper.create(context, palette, body, 0.28f);
        syncUi(true);
    }

    public static PitchSpeedSheet show(Context context, ThemePalette palette,
                                       int initialSemitones, double initialSpeed,
                                       boolean playing, Listener listener) {
        PitchSpeedSheet sheet = new PitchSpeedSheet(
                context, palette, initialSemitones, initialSpeed, playing, listener);
        sheet.dialog.show();
        return sheet;
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void dismiss() {
        if (dialog.isShowing()) dialog.dismiss();
    }

    public void updatePlayState(boolean playing) {
        this.playing = playing;
        UiUtil.tintIcon(miniPlayBtn, playing ? R.drawable.ic_pause : R.drawable.ic_play, palette.ink);
    }

    private void stepPitch(int delta, android.view.View view) {
        int next = Math.max(-6, Math.min(6, semitones + delta));
        if (next == semitones) return;
        semitones = next;
        if (semitones == 0) UiUtil.hapticConfirm(view);
        else UiUtil.hapticTick(view);
        syncUi(false);
        dispatchNow();
    }

    private void syncUi(boolean syncSlider) {
        pitchValueView.setText(UiUtil.formatSemitones(context, semitones));
        pitchValueView.setTextColor(semitones == 0 ? palette.ink : palette.primary);

        boolean canMinus = semitones > -6;
        boolean canPlus = semitones < 6;
        minusPitchBtn.setEnabled(canMinus);
        minusPitchBtn.setAlpha(canMinus ? 1f : 0.35f);
        plusPitchBtn.setEnabled(canPlus);
        plusPitchBtn.setAlpha(canPlus ? 1f : 0.35f);

        speedValueView.setText(String.format(Locale.US, "%.2f×", speed));
        speedValueView.setTextColor(Math.abs(speed - 1.0) < 0.005 ? palette.ink : palette.primary);

        if (syncSlider) {
            speedSlider.setValue((float) Math.max(0.50, Math.min(1.25, speed)));
        }
        for (int i = 0; i < SPEED_PRESETS.length; i++) {
            boolean active = Math.abs(SPEED_PRESETS[i] - speed) < 0.005;
            presetViews[i].setTextColor(active ? palette.onPrimary : palette.inkSecondary);
            presetViews[i].setBackground(UiUtil.rippleRounded(
                    context, active ? palette.primary : palette.surface, palette.ripple, 14f));
        }
        updatePlayState(playing);
    }

    private void dispatchNow() {
        listener.onParametersChanged(semitones, speed);
    }

    private TextView pillButton(String label, boolean compact) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(compact ? 12.5f : 14f);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(palette.ink);
        tv.setBackground(UiUtil.rippleRounded(context, palette.surface, palette.ripple, 14f));
        UiUtil.attachSpringPress(tv);
        return tv;
    }
}

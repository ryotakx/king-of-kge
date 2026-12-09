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
import dev.kareoke.prototype.ui.practice.VocalMixHelper;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import dev.kareoke.prototype.ui.widgets.SegmentedPillView;

/**
 * Real-time non-blocking vocal/accompaniment mixing bottom sheet.
 */
public final class VocalMixSheet {
    public interface Listener {
        void onMixChanged(float accompanimentMix, boolean vocalSolo, boolean commit);
        void onTogglePlayPause();
    }

    private int vocalPercent;
    private int preferredHalfMicPercent;
    private boolean vocalSolo;
    private boolean playing;
    private long lastSliderDispatchMs = 0L;

    private final SegmentedPillView modeSegmented;
    private final TextView mixValueView;
    private final Slider mixSlider;
    private final ImageView miniPlayBtn;
    private final TextView[] presetViews = new TextView[VocalMixHelper.PRESET_VOCAL_PERCENTS.length];
    private final ThemePalette palette;
    private final Context context;
    private final Listener listener;
    private final BottomSheetDialog dialog;

    private VocalMixSheet(Context context, ThemePalette palette,
                          int initialVocalPercent, int initialPreferredHalfMicPercent,
                          boolean initialVocalSolo, boolean playing, Listener listener) {
        this.context = context;
        this.palette = palette;
        this.vocalPercent = VocalMixHelper.clampVocalPercent(initialVocalPercent);
        this.preferredHalfMicPercent = VocalMixHelper.clampHalfMicPercent(initialPreferredHalfMicPercent);
        if (this.vocalPercent > 0 && this.vocalPercent < 100) {
            this.preferredHalfMicPercent = this.vocalPercent;
        }
        this.vocalSolo = initialVocalSolo;
        this.playing = playing;
        this.listener = listener;

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(context, 14));

        TextView title = new TextView(context);
        title.setText(R.string.vocal_mix_sheet_title);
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
        header.addView(miniPlayBtn, playLp);
        body.addView(header);

        // 4-mode segmented switcher
        modeSegmented = new SegmentedPillView(context);
        modeSegmented.setItems(
                context.getString(R.string.vocal_mix_original),
                context.getString(R.string.vocal_mix_half_mic),
                context.getString(R.string.vocal_mix_pure),
                context.getString(R.string.vocal_mix_solo));
        modeSegmented.applyTheme(palette);
        modeSegmented.setOnSelectListener(index -> {
            if (index == 0) {
                this.vocalSolo = false;
                this.vocalPercent = 100;
            } else if (index == 1) {
                this.vocalSolo = false;
                this.vocalPercent = VocalMixHelper.clampHalfMicPercent(this.preferredHalfMicPercent);
            } else if (index == 2) {
                this.vocalSolo = false;
                this.vocalPercent = 0;
            } else {
                this.vocalSolo = true;
            }
            syncUi(true);
            dispatchNow(true);
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 40));
        segLp.bottomMargin = UiUtil.dp(context, 12);
        body.addView(modeSegmented, segLp);

        // Mix slider card
        LinearLayout mixCard = new LinearLayout(context);
        mixCard.setOrientation(LinearLayout.VERTICAL);
        mixCard.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 20f));
        mixCard.setPadding(UiUtil.dp(context, 16), UiUtil.dp(context, 14),
                UiUtil.dp(context, 16), UiUtil.dp(context, 14));

        LinearLayout labelRow = new LinearLayout(context);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView mixLabel = new TextView(context);
        mixLabel.setText(R.string.vocal_mix_level_label);
        mixLabel.setTextSize(13.5f);
        mixLabel.setTextColor(palette.inkSecondary);
        labelRow.addView(mixLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        mixValueView = new TextView(context);
        mixValueView.setTextSize(15);
        mixValueView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        mixValueView.setFontFeatureSettings("tnum");
        labelRow.addView(mixValueView);
        mixCard.addView(labelRow);

        mixSlider = new Slider(context);
        mixSlider.setValueFrom(0f);
        mixSlider.setValueTo(100f);
        mixSlider.setStepSize(1f);
        mixSlider.setTickVisible(false);
        mixSlider.setTrackHeight(UiUtil.dp(context, 6));
        mixSlider.setThumbRadius(UiUtil.dp(context, 9));
        mixSlider.setTrackActiveTintList(ColorStateList.valueOf(palette.primary));
        mixSlider.setTrackInactiveTintList(ColorStateList.valueOf(palette.outlineSubtle));
        mixSlider.setThumbTintList(ColorStateList.valueOf(palette.primary));
        mixSlider.setHaloTintList(ColorStateList.valueOf(palette.withAlpha(palette.primary, 40)));
        mixSlider.setContentDescription(context.getString(R.string.vocal_mix_slider_cd));
        mixSlider.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser) return;
            int next = VocalMixHelper.clampVocalPercent(Math.round(value));
            if (next != this.vocalPercent && (next == 0 || next == 100
                    || next == VocalMixHelper.DEFAULT_HALF_MIC_VOCAL_PERCENT)) {
                UiUtil.hapticTick(slider);
            }
            this.vocalSolo = false;
            this.vocalPercent = next;
            if (next > 0 && next < 100) {
                this.preferredHalfMicPercent = next;
            }
            syncUi(false);
            long now = SystemClock.elapsedRealtime();
            if (now - lastSliderDispatchMs >= 35L) {
                lastSliderDispatchMs = now;
                dispatchNow(false);
            }
        });
        mixSlider.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override public void onStartTrackingTouch(Slider slider) {}
            @Override public void onStopTrackingTouch(Slider slider) {
                int finalVal = VocalMixHelper.clampVocalPercent(Math.round(slider.getValue()));
                VocalMixSheet.this.vocalSolo = false;
                VocalMixSheet.this.vocalPercent = finalVal;
                if (finalVal > 0 && finalVal < 100) {
                    VocalMixSheet.this.preferredHalfMicPercent = finalVal;
                }
                syncUi(false);
                dispatchNow(true);
            }
        });
        mixCard.addView(mixSlider);

        LinearLayout endsRow = new LinearLayout(context);
        endsRow.setOrientation(LinearLayout.HORIZONTAL);
        endsRow.setPadding(UiUtil.dp(context, 2), 0, UiUtil.dp(context, 2), UiUtil.dp(context, 10));
        TextView leftEnd = new TextView(context);
        leftEnd.setText(R.string.vocal_mix_end_pure);
        leftEnd.setTextSize(11.5f);
        leftEnd.setTextColor(palette.inkMuted);
        endsRow.addView(leftEnd, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView rightEnd = new TextView(context);
        rightEnd.setText(R.string.vocal_mix_end_orig);
        rightEnd.setTextSize(11.5f);
        rightEnd.setTextColor(palette.inkMuted);
        endsRow.addView(rightEnd);
        mixCard.addView(endsRow);

        LinearLayout presetsRow = new LinearLayout(context);
        presetsRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] presets = VocalMixHelper.PRESET_VOCAL_PERCENTS;
        for (int i = 0; i < presets.length; i++) {
            int preset = presets[i];
            TextView chip = presetChip(preset + "%");
            chip.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                this.vocalSolo = false;
                this.vocalPercent = preset;
                if (preset > 0 && preset < 100) {
                    this.preferredHalfMicPercent = preset;
                }
                syncUi(true);
                dispatchNow(true);
            });
            presetViews[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 36), 1f);
            if (i < presets.length - 1) lp.setMarginEnd(UiUtil.dp(context, 6));
            presetsRow.addView(chip, lp);
        }
        mixCard.addView(presetsRow);
        body.addView(mixCard);

        dialog = BottomSheetHelper.create(context, palette, body, 0.28f);
        syncUi(true);
    }

    public static VocalMixSheet show(Context context, ThemePalette palette,
                                     int initialVocalPercent, int initialPreferredHalfMicPercent,
                                     boolean initialVocalSolo, boolean playing, Listener listener) {
        VocalMixSheet sheet = new VocalMixSheet(context, palette, initialVocalPercent,
                initialPreferredHalfMicPercent, initialVocalSolo, playing, listener);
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

    private void syncUi(boolean syncSlider) {
        mixValueView.setText(VocalMixHelper.readoutLabel(context, vocalPercent, vocalSolo));
        mixValueView.setTextColor(!vocalSolo && vocalPercent == 100 ? palette.ink : palette.primary);
        modeSegmented.setSelectedIndex(VocalMixHelper.modeIndex(vocalPercent, vocalSolo), syncSlider);
        mixSlider.setEnabled(!vocalSolo);
        mixSlider.setAlpha(vocalSolo ? 0.45f : 1.0f);
        if (syncSlider) {
            mixSlider.setValue(vocalPercent);
        }
        int[] presets = VocalMixHelper.PRESET_VOCAL_PERCENTS;
        for (int i = 0; i < presets.length; i++) {
            boolean active = !vocalSolo && presets[i] == vocalPercent;
            presetViews[i].setTextColor(active ? palette.onPrimary : palette.inkSecondary);
            presetViews[i].setBackground(UiUtil.rippleRounded(
                    context, active ? palette.primary : palette.surface, palette.ripple, 14f));
        }
        updatePlayState(playing);
    }

    private void dispatchNow(boolean commit) {
        listener.onMixChanged(VocalMixHelper.mixFromVocalPercent(vocalPercent), vocalSolo, commit);
    }

    private TextView presetChip(String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setFontFeatureSettings("tnum");
        tv.setTextColor(palette.ink);
        tv.setBackground(UiUtil.rippleRounded(context, palette.surface, palette.ripple, 14f));
        UiUtil.attachSpringPress(tv);
        return tv;
    }
}

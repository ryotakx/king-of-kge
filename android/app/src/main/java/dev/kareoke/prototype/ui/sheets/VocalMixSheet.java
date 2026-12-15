package dev.kareoke.prototype.ui.sheets;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
        void onGoToModelDownload();
        void onGenerateAccompaniment();
        void onImportAccompaniment();
    }

    private boolean hasAccompaniment;
    private boolean modelReady;
    private int generatingPercent;
    private int vocalPercent;
    private int preferredHalfMicPercent;
    private boolean vocalSolo;
    private boolean playing;
    private long lastSliderDispatchMs = 0L;

    private final LinearLayout noAccompCard;
    private final TextView noAccompTitleView;
    private final TextView noAccompDescView;
    private final ProgressBar noAccompProgress;
    private final LinearLayout noAccompActions;
    private final TextView noAccompPrimaryBtn;
    private final TextView noAccompImportBtn;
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
                          boolean hasAccompaniment, boolean modelReady, int generatingPercent,
                          int initialVocalPercent, int initialPreferredHalfMicPercent,
                          boolean initialVocalSolo, boolean playing, Listener listener) {
        this.context = context;
        this.palette = palette;
        this.hasAccompaniment = hasAccompaniment;
        this.modelReady = modelReady;
        this.generatingPercent = generatingPercent;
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

        // No-accompaniment guidance banner (hidden when accompaniment exists)
        noAccompCard = new LinearLayout(context);
        noAccompCard.setOrientation(LinearLayout.VERTICAL);
        noAccompCard.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 18f));
        noAccompCard.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 12),
                UiUtil.dp(context, 14), UiUtil.dp(context, 12));

        noAccompTitleView = new TextView(context);
        noAccompTitleView.setTextSize(14.5f);
        noAccompTitleView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        noAccompTitleView.setTextColor(palette.ink);
        noAccompCard.addView(noAccompTitleView);

        noAccompDescView = new TextView(context);
        noAccompDescView.setTextSize(12.5f);
        noAccompDescView.setTextColor(palette.inkSecondary);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
        descLp.topMargin = UiUtil.dp(context, 4);
        noAccompCard.addView(noAccompDescView, descLp);

        noAccompProgress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        noAccompProgress.setMax(100);
        noAccompProgress.setProgressTintList(ColorStateList.valueOf(palette.primary));
        noAccompProgress.setProgressBackgroundTintList(ColorStateList.valueOf(palette.outlineSubtle));
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 6));
        progLp.topMargin = UiUtil.dp(context, 10);
        noAccompCard.addView(noAccompProgress, progLp);

        noAccompActions = new LinearLayout(context);
        noAccompActions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = UiUtil.dp(context, 10);

        noAccompPrimaryBtn = bannerActionButton(true);
        LinearLayout.LayoutParams priLp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 36), 1f);
        priLp.setMarginEnd(UiUtil.dp(context, 8));
        noAccompActions.addView(noAccompPrimaryBtn, priLp);

        noAccompImportBtn = bannerActionButton(false);
        noAccompImportBtn.setText(R.string.action_import_accomp);
        noAccompImportBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onImportAccompaniment();
        });
        noAccompActions.addView(noAccompImportBtn, new LinearLayout.LayoutParams(0, UiUtil.dp(context, 36), 1f));
        noAccompCard.addView(noAccompActions, actLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.bottomMargin = UiUtil.dp(context, 12);
        body.addView(noAccompCard, cardLp);

        // 4-mode segmented switcher
        modeSegmented = new SegmentedPillView(context);
        modeSegmented.setItems(
                context.getString(R.string.vocal_mix_original),
                context.getString(R.string.vocal_mix_half_mic),
                context.getString(R.string.vocal_mix_pure),
                context.getString(R.string.vocal_mix_solo));
        modeSegmented.applyTheme(palette);
        modeSegmented.setOnSelectListener(index -> {
            if (!this.hasAccompaniment && index != 0) {
                return;
            }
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
            if (this.hasAccompaniment) {
                dispatchNow(true);
            }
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
            if (!fromUser || !this.hasAccompaniment) return;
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
                if (!VocalMixSheet.this.hasAccompaniment) return;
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
                if (!this.hasAccompaniment) return;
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
                                     boolean hasAccompaniment, boolean modelReady, int generatingPercent,
                                     int initialVocalPercent, int initialPreferredHalfMicPercent,
                                     boolean initialVocalSolo, boolean playing, Listener listener) {
        VocalMixSheet sheet = new VocalMixSheet(context, palette, hasAccompaniment, modelReady,
                generatingPercent, initialVocalPercent, initialPreferredHalfMicPercent,
                initialVocalSolo, playing, listener);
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

    public void updateAccompanimentState(boolean hasAccompaniment, boolean modelReady,
                                         int generatingPercent, int vocalPercent, boolean vocalSolo) {
        int nextPct = hasAccompaniment ? VocalMixHelper.clampVocalPercent(vocalPercent) : 100;
        boolean nextSolo = hasAccompaniment && vocalSolo;
        if (this.hasAccompaniment == hasAccompaniment
                && this.modelReady == modelReady
                && this.generatingPercent == generatingPercent
                && (!hasAccompaniment || (this.vocalPercent == nextPct && this.vocalSolo == nextSolo))) {
            return;
        }
        this.hasAccompaniment = hasAccompaniment;
        this.modelReady = modelReady;
        this.generatingPercent = generatingPercent;
        if (hasAccompaniment) {
            this.vocalPercent = nextPct;
            this.vocalSolo = nextSolo;
            if (this.vocalPercent > 0 && this.vocalPercent < 100) {
                this.preferredHalfMicPercent = this.vocalPercent;
            }
        }
        syncUi(true);
    }

    private void syncUi(boolean syncSlider) {
        if (hasAccompaniment) {
            noAccompCard.setVisibility(View.GONE);
        } else {
            noAccompCard.setVisibility(View.VISIBLE);
            if (generatingPercent >= 0) {
                noAccompTitleView.setText(context.getString(R.string.vocal_mix_generating_title,
                        Math.max(0, Math.min(100, generatingPercent))));
                noAccompDescView.setText(R.string.vocal_mix_generating_desc);
                noAccompProgress.setVisibility(View.VISIBLE);
                noAccompProgress.setProgress(Math.max(0, Math.min(100, generatingPercent)));
                noAccompActions.setVisibility(View.GONE);
            } else if (!modelReady) {
                noAccompTitleView.setText(R.string.vocal_mix_no_model_title);
                noAccompDescView.setText(R.string.vocal_mix_no_model_desc);
                noAccompProgress.setVisibility(View.GONE);
                noAccompActions.setVisibility(View.VISIBLE);
                noAccompPrimaryBtn.setText(R.string.action_go_download_model);
                noAccompPrimaryBtn.setOnClickListener(v -> {
                    UiUtil.hapticTick(v);
                    dismiss();
                    listener.onGoToModelDownload();
                });
            } else {
                noAccompTitleView.setText(R.string.vocal_mix_no_accomp_title);
                noAccompDescView.setText(R.string.vocal_mix_no_accomp_desc);
                noAccompProgress.setVisibility(View.GONE);
                noAccompActions.setVisibility(View.VISIBLE);
                noAccompPrimaryBtn.setText(R.string.action_generate_accomp);
                noAccompPrimaryBtn.setOnClickListener(v -> {
                    UiUtil.hapticTick(v);
                    listener.onGenerateAccompaniment();
                });
            }
        }

        int displayPercent = hasAccompaniment ? vocalPercent : 100;
        boolean displaySolo = hasAccompaniment && vocalSolo;
        mixValueView.setText(VocalMixHelper.readoutLabel(context, displayPercent, displaySolo));
        mixValueView.setTextColor(!displaySolo && displayPercent == 100 ? palette.ink : palette.primary);
        modeSegmented.setEnabledItems(true, hasAccompaniment, hasAccompaniment, hasAccompaniment);
        modeSegmented.setSelectedIndex(VocalMixHelper.modeIndex(displayPercent, displaySolo), syncSlider);
        boolean sliderEnabled = hasAccompaniment && !displaySolo;
        mixSlider.setEnabled(sliderEnabled);
        mixSlider.setAlpha(sliderEnabled ? 1.0f : 0.42f);
        if (syncSlider) {
            mixSlider.setValue(displayPercent);
        }
        int[] presets = VocalMixHelper.PRESET_VOCAL_PERCENTS;
        for (int i = 0; i < presets.length; i++) {
            boolean active = hasAccompaniment && !displaySolo && presets[i] == displayPercent;
            presetViews[i].setEnabled(hasAccompaniment);
            presetViews[i].setAlpha(hasAccompaniment ? 1.0f : 0.42f);
            presetViews[i].setTextColor(active ? palette.onPrimary : palette.inkSecondary);
            presetViews[i].setBackground(UiUtil.rippleRounded(
                    context, active ? palette.primary : palette.surface, palette.ripple, 14f));
        }
        updatePlayState(playing);
    }

    private void dispatchNow(boolean commit) {
        if (!hasAccompaniment) return;
        listener.onMixChanged(VocalMixHelper.mixFromVocalPercent(vocalPercent), vocalSolo, commit);
    }

    private TextView bannerActionButton(boolean primary) {
        TextView tv = new TextView(context);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(primary ? palette.onPrimary : palette.ink);
        tv.setBackground(UiUtil.rippleRounded(
                context, primary ? palette.primary : palette.surface, palette.ripple, 14f));
        UiUtil.attachSpringPress(tv);
        return tv;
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

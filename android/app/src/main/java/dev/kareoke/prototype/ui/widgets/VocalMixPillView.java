package dev.kareoke.prototype.ui.widgets;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.practice.VocalMixHelper;

/**
 * Split studio pill for original/accompaniment mixing:
 * left tap cycles Original -> Half-mic -> Pure accompaniment;
 * right tune button opens the real-time VocalMixSheet.
 */
public final class VocalMixPillView extends LinearLayout {
    public interface Listener {
        void onQuickCycle();
        void onOpenMixSheet();
    }

    private final TextView cycleBtn;
    private final View divider;
    private final ImageView tuneBtn;

    private ThemePalette palette;
    private int vocalPercent = 100;
    private boolean vocalSolo = false;
    private boolean hasAccompaniment = true;
    private Listener listener;

    public VocalMixPillView(Context context) {
        super(context);
        setOrientation(LinearLayout.HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipToOutline(true);

        cycleBtn = new TextView(context);
        cycleBtn.setTextSize(13);
        cycleBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        cycleBtn.setGravity(Gravity.CENTER);
        cycleBtn.setSingleLine(true);
        cycleBtn.setEllipsize(TextUtils.TruncateAt.END);
        cycleBtn.setFontFeatureSettings("tnum");
        cycleBtn.setPadding(UiUtil.dp(context, 10), 0, UiUtil.dp(context, 6), 0);
        cycleBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            if (listener == null) return;
            if (!hasAccompaniment) {
                listener.onOpenMixSheet();
            } else {
                listener.onQuickCycle();
            }
        });
        UiUtil.attachSpringPress(cycleBtn);
        addView(cycleBtn, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

        divider = new View(context);
        addView(divider, new LayoutParams(Math.max(1, UiUtil.dp(context, 1)), UiUtil.dp(context, 18)));

        tuneBtn = new ImageView(context);
        tuneBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        tuneBtn.setPadding(UiUtil.dp(context, 9), UiUtil.dp(context, 9),
                UiUtil.dp(context, 9), UiUtil.dp(context, 9));
        tuneBtn.setContentDescription(context.getString(R.string.vocal_mix_tune_cd));
        tuneBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            if (listener != null) listener.onOpenMixSheet();
        });
        UiUtil.attachSpringPress(tuneBtn);
        addView(tuneBtn, new LayoutParams(UiUtil.dp(context, 38), LayoutParams.MATCH_PARENT));

        updateLabel();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setVocalPercent(int vocalPercent) {
        setState(vocalPercent, false);
    }

    public void setState(int vocalPercent, boolean vocalSolo) {
        setState(vocalPercent, vocalSolo, true);
    }

    public void setState(int vocalPercent, boolean vocalSolo, boolean hasAccompaniment) {
        int clamped = hasAccompaniment ? VocalMixHelper.clampVocalPercent(vocalPercent) : 100;
        boolean effectiveSolo = hasAccompaniment && vocalSolo;
        if (this.vocalPercent == clamped
                && this.vocalSolo == effectiveSolo
                && this.hasAccompaniment == hasAccompaniment
                && cycleBtn.getText().length() > 0) {
            return;
        }
        this.vocalPercent = clamped;
        this.vocalSolo = effectiveSolo;
        this.hasAccompaniment = hasAccompaniment;
        updateLabel();
        applyStyle();
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        applyStyle();
    }

    private void updateLabel() {
        String label = VocalMixHelper.pillLabel(getContext(), vocalPercent, vocalSolo);
        cycleBtn.setText(label);
        cycleBtn.setContentDescription(getContext().getString(R.string.vocal_mix_pill_cd, label));
    }

    private void applyStyle() {
        if (palette == null) return;
        int bgColor;
        int fgColor;
        int divColor;
        if (vocalSolo) {
            bgColor = palette.surfaceAccentTint;
            fgColor = palette.primary;
            divColor = palette.withAlpha(palette.primary, 80);
        } else if (vocalPercent >= 100) {
            bgColor = palette.surfaceVariant;
            fgColor = palette.ink;
            divColor = palette.outlineSubtle;
        } else if (vocalPercent <= 0) {
            bgColor = palette.primary;
            fgColor = palette.onPrimary;
            divColor = palette.withAlpha(palette.onPrimary, 80);
        } else {
            bgColor = palette.surfaceAccentTint;
            fgColor = palette.primary;
            divColor = palette.withAlpha(palette.primary, 65);
        }
        setBackground(UiUtil.rounded(getContext(), bgColor, 20f));
        cycleBtn.setTextColor(fgColor);
        cycleBtn.setBackground(UiUtil.rippleRounded(getContext(), Color.TRANSPARENT, palette.ripple, 20f));
        divider.setBackgroundColor(divColor);
        UiUtil.tintIcon(tuneBtn, R.drawable.ic_tune, fgColor);
        tuneBtn.setBackground(UiUtil.rippleRounded(getContext(), Color.TRANSPARENT, palette.ripple, 20f));
    }
}

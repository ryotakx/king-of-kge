package dev.kareoke.prototype.ui.practice;

import android.content.Context;
import dev.kareoke.prototype.R;

/**
 * Pure value conversions, cycle transitions, and labels for original/accompaniment mixing.
 * {@code mix} is the accompaniment ratio in [0, 1]: 0.0 = 100% original, 1.0 = 100% accompaniment.
 */
public final class VocalMixHelper {
    public static final int DEFAULT_HALF_MIC_VOCAL_PERCENT = 30;
    public static final int[] PRESET_VOCAL_PERCENTS = {0, 15, 30, 50, 100};

    private VocalMixHelper() {}

    public static float clampMix(float mix) {
        if (!Float.isFinite(mix)) return 0.0f;
        return Math.max(0.0f, Math.min(1.0f, mix));
    }

    public static int clampVocalPercent(int percent) {
        return Math.max(0, Math.min(100, percent));
    }

    public static int clampHalfMicPercent(int percent) {
        if (percent < 1 || percent > 99) return DEFAULT_HALF_MIC_VOCAL_PERCENT;
        return percent;
    }

    public static float mixFromVocalPercent(int vocalPercent) {
        int clamped = clampVocalPercent(vocalPercent);
        return (100 - clamped) / 100.0f;
    }

    public static int vocalPercentFromMix(float mix) {
        return clampVocalPercent(Math.round((1.0f - clampMix(mix)) * 100.0f));
    }

    /**
     * Cycles: Original (100%) -> Half-mic (preferred 1..99%) -> Pure accompaniment (0%) -> Original.
     */
    public static int nextCycleVocalPercent(int currentVocalPercent, int preferredHalfMicPercent) {
        int current = clampVocalPercent(currentVocalPercent);
        if (current == 100) return clampHalfMicPercent(preferredHalfMicPercent);
        if (current > 0) return 0;
        return 100;
    }

    /**
     * Maps vocal percent to 3-segment index: 0 = Original, 1 = Half-mic, 2 = Pure accompaniment.
     */
    public static int modeIndexFromVocalPercent(int vocalPercent) {
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return 0;
        if (clamped > 0) return 1;
        return 2;
    }

    public static int modeIndex(int vocalPercent, boolean vocalSolo) {
        if (vocalSolo) return 3;
        return modeIndexFromVocalPercent(vocalPercent);
    }

    /**
     * Cycles across 4 modes: Original (0) -> Half-mic (1) -> Pure backing (2) -> Vocal solo (3) -> Original (0).
     * Returns [nextVocalPercent, nextVocalSoloFlag (0 or 1)].
     */
    public static int[] nextCycleState(int vocalPercent, boolean vocalSolo, int rememberedHalfMic) {
        switch (modeIndex(vocalPercent, vocalSolo)) {
            case 0:
                return new int[]{clampHalfMicPercent(rememberedHalfMic), 0};
            case 1:
                return new int[]{0, 0};
            case 2:
                return new int[]{clampVocalPercent(vocalPercent), 1};
            default:
                return new int[]{100, 0};
        }
    }

    public static String pillLabel(int vocalPercent) {
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return "原唱";
        if (clamped <= 0) return "纯伴奏";
        return "半开 " + clamped + "%";
    }

    public static String pillLabel(Context context, int vocalPercent) {
        return pillLabel(context, vocalPercent, false);
    }

    public static String pillLabel(Context context, int vocalPercent, boolean vocalSolo) {
        if (vocalSolo) return context.getString(R.string.vocal_mix_solo);
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return context.getString(R.string.vocal_mix_original);
        if (clamped <= 0) return context.getString(R.string.vocal_mix_pure);
        return context.getString(R.string.vocal_mix_half_fmt, clamped);
    }

    public static String toastLabel(int vocalPercent) {
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return "已切回原唱";
        if (clamped <= 0) return "已切至纯伴奏";
        return "半开麦 · 原声 " + clamped + "%";
    }

    public static String toastLabel(Context context, int vocalPercent) {
        return toastLabel(context, vocalPercent, false);
    }

    public static String toastLabel(Context context, int vocalPercent, boolean vocalSolo) {
        if (vocalSolo) return context.getString(R.string.vocal_mix_toast_solo);
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return context.getString(R.string.vocal_mix_toast_original);
        if (clamped <= 0) return context.getString(R.string.vocal_mix_toast_pure);
        return context.getString(R.string.vocal_mix_toast_half, clamped);
    }

    public static String miniPlayerBadge(int vocalPercent) {
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return "";
        if (clamped <= 0) return "纯伴奏";
        return "半开 " + clamped + "%";
    }

    public static String miniPlayerBadge(Context context, int vocalPercent) {
        return miniPlayerBadge(context, vocalPercent, false);
    }

    public static String miniPlayerBadge(Context context, int vocalPercent, boolean vocalSolo) {
        if (vocalSolo) return context.getString(R.string.vocal_mix_solo);
        int clamped = clampVocalPercent(vocalPercent);
        if (clamped >= 100) return "";
        if (clamped <= 0) return context.getString(R.string.vocal_mix_pure);
        return context.getString(R.string.vocal_mix_half_fmt, clamped);
    }

    public static String readoutLabel(int vocalPercent) {
        int clamped = clampVocalPercent(vocalPercent);
        return "原声 " + clamped + "% · 伴奏 " + (100 - clamped) + "%";
    }

    public static String readoutLabel(Context context, int vocalPercent) {
        return readoutLabel(context, vocalPercent, false);
    }

    public static String readoutLabel(Context context, int vocalPercent, boolean vocalSolo) {
        if (vocalSolo) return context.getString(R.string.vocal_mix_readout_solo);
        int clamped = clampVocalPercent(vocalPercent);
        return context.getString(R.string.vocal_mix_readout_fmt, clamped, 100 - clamped);
    }
}

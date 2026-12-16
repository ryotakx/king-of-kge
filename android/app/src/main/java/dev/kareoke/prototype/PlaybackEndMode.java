package dev.kareoke.prototype;

import android.content.Context;
import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;

public enum PlaybackEndMode {
    STOP("stop", R.drawable.ic_end_stop, R.string.playback_end_mode_stop),
    REPEAT_ONE("repeat_one", R.drawable.ic_repeat_one, R.string.playback_end_mode_repeat_one),
    SEQUENCE("sequence", R.drawable.ic_repeat_sequence, R.string.playback_end_mode_sequence);

    private static final String PREFS = "kareoke_playback_prefs";
    private static final String KEY_END_MODE = "playback_end_mode";

    public final String key;
    @DrawableRes public final int iconRes;
    @StringRes public final int labelRes;

    PlaybackEndMode(String key, @DrawableRes int iconRes, @StringRes int labelRes) {
        this.key = key;
        this.iconRes = iconRes;
        this.labelRes = labelRes;
    }

    public PlaybackEndMode next() {
        PlaybackEndMode[] values = values();
        return values[(ordinal() + 1) % values.length];
    }

    public static PlaybackEndMode fromKey(String key) {
        if (key != null) {
            for (PlaybackEndMode mode : values()) {
                if (mode.key.equals(key)) return mode;
            }
        }
        return STOP;
    }

    public static PlaybackEndMode load(Context context) {
        if (context == null) return STOP;
        String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_END_MODE, STOP.key);
        return fromKey(key);
    }

    public static void save(Context context, PlaybackEndMode mode) {
        if (context == null || mode == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_END_MODE, mode.key).apply();
    }
}

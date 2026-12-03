package dev.kareoke.prototype.ui;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import androidx.core.content.ContextCompat;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import dev.kareoke.prototype.R;
import java.util.Locale;

/**
 * Shared UI geometry, spring micro-interactions, haptics, and formatting helpers.
 */
public final class UiUtil {
    private UiUtil() {}

    public static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context context, float value) {
        return value * context.getResources().getDisplayMetrics().density;
    }

    public static boolean animationsEnabled() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    public static GradientDrawable rounded(Context context, int fillColor, float radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fillColor);
        shape.setCornerRadius(dpf(context, radiusDp));
        return shape;
    }

    public static GradientDrawable roundedStroke(Context context, int fillColor, int strokeColor,
                                                 float strokeDp, float radiusDp) {
        GradientDrawable shape = rounded(context, fillColor, radiusDp);
        shape.setStroke(Math.max(1, dp(context, strokeDp)), strokeColor);
        return shape;
    }

    public static Drawable rippleRounded(Context context, int fillColor, int rippleColor, float radiusDp) {
        GradientDrawable content = rounded(context, fillColor, radiusDp);
        GradientDrawable mask = rounded(context, Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static Drawable rippleStroke(Context context, int fillColor, int strokeColor,
                                        float strokeDp, int rippleColor, float radiusDp) {
        GradientDrawable content = roundedStroke(context, fillColor, strokeColor, strokeDp, radiusDp);
        GradientDrawable mask = rounded(context, Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static void tintIcon(ImageView view, int iconRes, int tintColor) {
        Drawable drawable = ContextCompat.getDrawable(view.getContext(), iconRes);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setTint(tintColor);
            view.setImageDrawable(drawable);
        }
    }

    public static void hapticTick(View view) {
        if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    public static void hapticConfirm(View view) {
        if (view != null) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void attachSpringPress(View view) {
        view.setOnTouchListener((v, event) -> {
            if (!v.isEnabled() || !animationsEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.965f).scaleY(0.965f).setDuration(85).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                springToScale(v, 1.0f);
            }
            return false;
        });
    }

    private static void springToScale(View view, float target) {
        SpringAnimation sx = new SpringAnimation(view, DynamicAnimation.SCALE_X, target);
        sx.getSpring().setDampingRatio(0.72f).setStiffness(520f);
        SpringAnimation sy = new SpringAnimation(view, DynamicAnimation.SCALE_Y, target);
        sy.getSpring().setDampingRatio(0.72f).setStiffness(520f);
        sx.start();
        sy.start();
    }

    public static String formatDuration(long frames, int sampleRate) {
        long rate = sampleRate > 0 ? sampleRate : 44_100L;
        long totalSeconds = Math.max(0L, frames) / rate;
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    public static String formatTimeExact(long frames, int sampleRate) {
        long rate = sampleRate > 0 ? sampleRate : 44_100L;
        long safeFrames = Math.max(0L, frames);
        long totalMillis = Math.round(safeFrames * 1000.0 / rate);
        return formatMillisExact(totalMillis);
    }

    public static String formatMillisExact(long millis) {
        long safe = Math.max(0L, millis);
        long minutes = safe / 60_000L;
        long seconds = (safe % 60_000L) / 1000L;
        long centis = (safe % 1000L) / 10L;
        return String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, centis);
    }

    public static String formatSemitones(double semitones) {
        int rounded = (int) Math.rint(semitones);
        if (rounded == 0) return "原调";
        return (rounded > 0 ? "升 " : "降 ") + Math.abs(rounded) + " 半音";
    }

    public static String formatSemitones(Context context, double semitones) {
        int rounded = (int) Math.rint(semitones);
        if (rounded == 0) return context.getString(R.string.pitch_original);
        return context.getString(rounded > 0 ? R.string.pitch_up_fmt : R.string.pitch_down_fmt, Math.abs(rounded));
    }

    public static String formatSemitonesShort(double semitones) {
        int rounded = (int) Math.rint(semitones);
        if (rounded == 0) return "+0";
        return (rounded > 0 ? "+" : "−") + Math.abs(rounded);
    }

    public static String formatTrackBadgeSummary(double semitones, double speed) {
        int pitch = (int) Math.rint(semitones);
        boolean pitchChanged = pitch != 0;
        boolean speedChanged = Math.abs(speed - 1.0) >= 0.005;
        if (!pitchChanged && !speedChanged) return "";
        StringBuilder sb = new StringBuilder();
        if (pitchChanged) {
            sb.append(pitch > 0 ? "升" : "降").append(Math.abs(pitch));
        }
        if (speedChanged) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(String.format(Locale.US, "%.2f×", speed));
        }
        return sb.toString();
    }

    public static String formatTrackBadgeSummary(Context context, double semitones, double speed) {
        int pitch = (int) Math.rint(semitones);
        boolean pitchChanged = pitch != 0;
        boolean speedChanged = Math.abs(speed - 1.0) >= 0.005;
        if (!pitchChanged && !speedChanged) return "";
        StringBuilder sb = new StringBuilder();
        if (pitchChanged) {
            sb.append(context.getString(pitch > 0 ? R.string.pitch_up_short : R.string.pitch_down_short, Math.abs(pitch)));
        }
        if (speedChanged) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(String.format(Locale.US, "%.2f×", speed));
        }
        return sb.toString();
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }
}

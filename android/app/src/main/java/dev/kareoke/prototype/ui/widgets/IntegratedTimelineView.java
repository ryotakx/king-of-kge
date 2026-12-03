package dev.kareoke.prototype.ui.widgets;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;

/**
 * Unified timeline bar rendering playback progress and [A, B) loop bounds inside one track.
 */
public final class IntegratedTimelineView extends View {
    public interface Listener {
        void onScrubStart();
        void onScrubProgress(float fraction);
        void onScrubEnd(float fraction);
    }

    private ThemePalette palette;
    private float progress = 0f;
    private float loopStart = -1f;
    private float loopEnd = -1f;
    private boolean loopEnabled = false;
    private boolean scrubbing = false;
    private float expandFactor = 0f;
    private Listener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint loopPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private SpringAnimation expandAnim;

    private static final FloatPropertyCompat<IntegratedTimelineView> EXPAND_PROP =
            new FloatPropertyCompat<IntegratedTimelineView>("expandFactor") {
                @Override public float getValue(IntegratedTimelineView view) {
                    return view.expandFactor;
                }

                @Override public void setValue(IntegratedTimelineView view, float value) {
                    view.expandFactor = value;
                    view.invalidate();
                }
            };

    public IntegratedTimelineView(Context context) {
        super(context);
        setContentDescription(context.getString(dev.kareoke.prototype.R.string.cd_timeline));
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        invalidate();
    }

    public void setProgressFraction(float fraction) {
        if (scrubbing) return;
        this.progress = clamp01(fraction);
        invalidate();
    }

    public void setLoopBounds(float startFraction, float endFraction, boolean enabled) {
        this.loopStart = startFraction;
        this.loopEnd = endFraction;
        this.loopEnabled = enabled;
        invalidate();
    }

    public boolean isScrubbing() {
        return scrubbing;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int h = resolveSize(UiUtil.dp(getContext(), 34), heightMeasureSpec);
        int w = resolveSize(UiUtil.dp(getContext(), 200), widthMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (palette == null) return;
        float pad = UiUtil.dpf(getContext(), 10f);
        float trackW = Math.max(1f, getWidth() - 2f * pad);
        float cy = getHeight() / 2f;
        float trackH = UiUtil.dpf(getContext(), 4.5f + 2.5f * expandFactor);
        float top = cy - trackH / 2f;
        float bottom = cy + trackH / 2f;

        trackPaint.setColor(palette.surfaceVariant);
        rect.set(pad, top, pad + trackW, bottom);
        canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, trackPaint);

        if (loopStart >= 0f && loopEnd > loopStart) {
            float ax = pad + trackW * clamp01(loopStart);
            float bx = pad + trackW * clamp01(loopEnd);
            int loopColor = loopEnabled
                    ? palette.withAlpha(palette.primary, 92)
                    : palette.withAlpha(palette.inkMuted, 72);
            loopPaint.setColor(loopColor);
            rect.set(ax, top - UiUtil.dpf(getContext(), 1.5f), bx, bottom + UiUtil.dpf(getContext(), 1.5f));
            canvas.drawRoundRect(rect, trackH, trackH, loopPaint);

            markerPaint.setColor(loopEnabled ? palette.primary : palette.inkMuted);
            float markerH = UiUtil.dpf(getContext(), 12f);
            float markerW = UiUtil.dpf(getContext(), 2.5f);
            rect.set(ax - markerW / 2f, cy - markerH / 2f, ax + markerW / 2f, cy + markerH / 2f);
            canvas.drawRoundRect(rect, markerW / 2f, markerW / 2f, markerPaint);
            rect.set(bx - markerW / 2f, cy - markerH / 2f, bx + markerW / 2f, cy + markerH / 2f);
            canvas.drawRoundRect(rect, markerW / 2f, markerW / 2f, markerPaint);
        }

        float px = pad + trackW * clamp01(progress);
        progressPaint.setColor(isEnabled() ? palette.primary : palette.inkMuted);
        rect.set(pad, top, Math.max(pad, px), bottom);
        canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, progressPaint);

        if (isEnabled()) {
            float thumbR = UiUtil.dpf(getContext(), 6.5f + 2.5f * expandFactor);
            thumbPaint.setColor(palette.primary);
            canvas.drawCircle(px, cy, thumbR, thumbPaint);
            thumbPaint.setColor(palette.surface);
            canvas.drawCircle(px, cy, thumbR * 0.42f, thumbPaint);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float pad = UiUtil.dpf(getContext(), 10f);
        float trackW = Math.max(1f, getWidth() - 2f * pad);
        float fraction = clamp01((event.getX() - pad) / trackW);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scrubbing = true;
                progress = fraction;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                animateExpand(1f);
                UiUtil.hapticTick(this);
                if (listener != null) {
                    listener.onScrubStart();
                    listener.onScrubProgress(fraction);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                progress = fraction;
                if (listener != null) listener.onScrubProgress(fraction);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                scrubbing = false;
                progress = fraction;
                animateExpand(0f);
                if (listener != null) listener.onScrubEnd(fraction);
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void animateExpand(float target) {
        if (expandAnim != null) expandAnim.cancel();
        if (!UiUtil.animationsEnabled()) {
            expandFactor = target;
            invalidate();
            return;
        }
        expandAnim = new SpringAnimation(this, EXPAND_PROP, target);
        expandAnim.getSpring().setDampingRatio(0.75f).setStiffness(480f);
        expandAnim.start();
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}

package dev.kareoke.prototype.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import dev.kareoke.prototype.ui.UiUtil;

/**
 * Lightweight 3-bar audio activity indicator for the mini player and active library item.
 */
public final class WaveformBarsView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean playing = false;
    private int barColor = 0xFF2D674E;

    private final Runnable frameTicker = new Runnable() {
        @Override public void run() {
            if (playing && isAttachedToWindow() && isShown() && UiUtil.animationsEnabled()) {
                invalidate();
                postOnAnimationDelayed(this, 40L);
            }
        }
    };

    public WaveformBarsView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setColor(int color) {
        this.barColor = color;
        invalidate();
    }

    public void setPlaying(boolean playing) {
        if (this.playing == playing) return;
        this.playing = playing;
        removeCallbacks(frameTicker);
        if (playing && isAttachedToWindow() && isShown() && UiUtil.animationsEnabled()) {
            postOnAnimation(frameTicker);
        }
        invalidate();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        removeCallbacks(frameTicker);
        if (playing && isAttachedToWindow() && isShown() && UiUtil.animationsEnabled()) {
            postOnAnimation(frameTicker);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (playing && isShown() && UiUtil.animationsEnabled()) {
            removeCallbacks(frameTicker);
            postOnAnimation(frameTicker);
        }
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(frameTicker);
        super.onDetachedFromWindow();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = resolveSize(UiUtil.dp(getContext(), 20), widthMeasureSpec);
        int h = resolveSize(UiUtil.dp(getContext(), 18), heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setColor(barColor);
        float w = getWidth();
        float h = getHeight();
        float barW = UiUtil.dpf(getContext(), 3.2f);
        float gap = Math.max(UiUtil.dpf(getContext(), 2.5f), (w - 3f * barW) / 2f);
        float startX = (w - (3f * barW + 2f * gap)) / 2f;
        long now = SystemClock.uptimeMillis();

        for (int i = 0; i < 3; i++) {
            float level;
            if (!playing || !UiUtil.animationsEnabled()) {
                level = i == 1 ? 0.55f : 0.34f;
            } else {
                double phase = (now / 170.0) + i * 1.45;
                level = (float) (0.32 + 0.62 * (0.5 + 0.5 * Math.sin(phase)));
            }
            float barH = Math.max(barW, h * level);
            float left = startX + i * (barW + gap);
            float top = h - barH;
            rect.set(left, top, left + barW, h);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint);
        }
    }
}

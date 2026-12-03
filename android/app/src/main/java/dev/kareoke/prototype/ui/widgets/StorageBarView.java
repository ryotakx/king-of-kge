package dev.kareoke.prototype.ui.widgets;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import dev.kareoke.prototype.ui.UiUtil;

/**
 * Segmented horizontal storage breakdown bar (tracks / accompaniments / cache).
 */
public final class StorageBarView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private long[] segments = new long[0];
    private int[] colors = new int[0];
    private int trackBgColor = 0xFFEAECE8;

    public StorageBarView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setData(long[] segments, int[] colors, int trackBgColor) {
        this.segments = segments == null ? new long[0] : segments;
        this.colors = colors == null ? new int[0] : colors;
        this.trackBgColor = trackBgColor;
        invalidate();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = resolveSize(UiUtil.dp(getContext(), 200), widthMeasureSpec);
        int h = resolveSize(UiUtil.dp(getContext(), 10), heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float r = h / 2f;

        paint.setColor(trackBgColor);
        rect.set(0f, 0f, w, h);
        canvas.drawRoundRect(rect, r, r, paint);

        long total = 0L;
        int nonZeroCount = 0;
        for (long v : segments) {
            if (v > 0L) {
                total += v;
                nonZeroCount++;
            }
        }
        if (total <= 0L || colors.length < segments.length) return;

        float gap = nonZeroCount > 1 ? UiUtil.dpf(getContext(), 2.5f) : 0f;
        float usableW = Math.max(0f, w - gap * (nonZeroCount - 1));
        float minSegW = Math.min(h, usableW / nonZeroCount);

        float x = 0f;
        int drawn = 0;
        for (int i = 0; i < segments.length; i++) {
            long val = segments[i];
            if (val <= 0L) continue;
            drawn++;
            float segW = (drawn == nonZeroCount)
                    ? Math.max(minSegW, w - x)
                    : Math.max(minSegW, usableW * (val / (float) total));
            if (x + segW > w) segW = w - x;
            paint.setColor(colors[i]);
            rect.set(x, 0f, x + segW, h);
            canvas.drawRoundRect(rect, r, r, paint);
            x += segW + gap;
        }
    }
}

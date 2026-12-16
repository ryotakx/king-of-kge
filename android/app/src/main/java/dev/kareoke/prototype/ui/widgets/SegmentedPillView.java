package dev.kareoke.prototype.ui.widgets;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;

/**
 * FlClash-inspired sliding segmented pill control with spring indicator motion.
 */
public final class SegmentedPillView extends View {
    public interface OnSelectListener {
        void onSelected(int index);
    }

    private String[] items = new String[0];
    private boolean[] enabledItems;
    private int selectedIndex = 0;
    private float indicatorPos = 0f;
    private ThemePalette palette;
    private boolean primaryIndicator = true;
    private OnSelectListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private SpringAnimation slideAnim;

    private static final FloatPropertyCompat<SegmentedPillView> INDICATOR_PROP =
            new FloatPropertyCompat<SegmentedPillView>("indicatorPos") {
                @Override public float getValue(SegmentedPillView view) {
                    return view.indicatorPos;
                }

                @Override public void setValue(SegmentedPillView view, float value) {
                    view.indicatorPos = value;
                    view.invalidate();
                }
            };

    public SegmentedPillView(Context context) {
        super(context);
        setClickable(true);
        setFocusable(true);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        textPaint.setTextSize(UiUtil.dpf(context, 13.5f));
    }

    public void setItems(String... labels) {
        this.items = labels == null ? new String[0] : labels;
        this.enabledItems = null;
        if (selectedIndex >= items.length) {
            selectedIndex = 0;
            indicatorPos = 0f;
        }
        requestLayout();
        invalidate();
    }

    public void setEnabledItems(boolean... enabled) {
        if (enabled == null) {
            this.enabledItems = null;
        } else {
            this.enabledItems = enabled.clone();
        }
        invalidate();
    }

    private boolean isItemEnabled(int index) {
        return enabledItems == null || index < 0 || index >= enabledItems.length || enabledItems[index];
    }

    public void setPrimaryIndicator(boolean primaryIndicator) {
        this.primaryIndicator = primaryIndicator;
        invalidate();
    }

    public void setOnSelectListener(OnSelectListener listener) {
        this.listener = listener;
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        invalidate();
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (items.length == 0) return;
        int clamped = Math.max(0, Math.min(items.length - 1, index));
        boolean changed = selectedIndex != clamped;
        selectedIndex = clamped;
        updateContentDescription();
        if (slideAnim != null) slideAnim.cancel();
        if (!animate || !UiUtil.animationsEnabled()) {
            indicatorPos = clamped;
            invalidate();
        } else if (changed || Math.abs(indicatorPos - clamped) > 0.001f) {
            slideAnim = new SpringAnimation(this, INDICATOR_PROP, clamped);
            slideAnim.getSpring().setDampingRatio(0.84f).setStiffness(440f);
            slideAnim.start();
        }
    }

    private void updateContentDescription() {
        if (selectedIndex >= 0 && selectedIndex < items.length) {
            setContentDescription(items[selectedIndex]);
        }
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredH = UiUtil.dp(getContext(), 40);
        int desiredW = UiUtil.dp(getContext(), Math.max(120, items.length * 72));
        int w = resolveSize(desiredW, widthMeasureSpec);
        int h = resolveSize(desiredH, heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (palette == null || items.length == 0) return;
        float w = getWidth();
        float h = getHeight();
        float pad = UiUtil.dpf(getContext(), 3f);
        float radius = h / 2f;

        trackPaint.setColor(palette.surfaceVariant);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, radius, radius, trackPaint);

        float segW = (w - 2 * pad) / items.length;
        float indLeft = pad + indicatorPos * segW;
        float indRadius = (h - 2 * pad) / 2f;
        indicatorPaint.setColor(primaryIndicator ? palette.primary : palette.surface);
        rect.set(indLeft, pad, indLeft + segW, h - pad);
        canvas.drawRoundRect(rect, indRadius, indRadius, indicatorPaint);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = h / 2f - (fm.ascent + fm.descent) / 2f;
        for (int i = 0; i < items.length; i++) {
            float centerX = pad + (i + 0.5f) * segW;
            float dist = Math.abs(indicatorPos - i);
            boolean active = dist < 0.5f;
            boolean itemEnabled = isItemEnabled(i);
            if (!itemEnabled) {
                textPaint.setColor(palette.withAlpha(palette.inkMuted, 110));
            } else if (primaryIndicator) {
                textPaint.setColor(active ? palette.onPrimary : palette.inkSecondary);
            } else {
                textPaint.setColor(active ? palette.ink : palette.inkSecondary);
            }
            canvas.drawText(items[i], centerX, textY, textPaint);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || items.length == 0) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float pad = UiUtil.dpf(getContext(), 3f);
            float segW = Math.max(1f, (getWidth() - 2 * pad) / items.length);
            int idx = (int) ((event.getX() - pad) / segW);
            idx = Math.max(0, Math.min(items.length - 1, idx));
            if (!isItemEnabled(idx)) {
                return true;
            }
            if (idx != selectedIndex) {
                setSelectedIndex(idx, true);
                UiUtil.hapticTick(this);
                if (listener != null) listener.onSelected(idx);
            } else if (items.length == 2 && isItemEnabled(1 - selectedIndex)) {
                int toggled = 1 - selectedIndex;
                setSelectedIndex(toggled, true);
                UiUtil.hapticTick(this);
                if (listener != null) listener.onSelected(toggled);
            }
            performClick();
        }
        return true;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }
}

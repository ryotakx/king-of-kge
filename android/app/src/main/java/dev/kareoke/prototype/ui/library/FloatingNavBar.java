package dev.kareoke.prototype.ui.library;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;

/**
 * FlClash-inspired floating pill navigation bar with spring indicator transition.
 */
public final class FloatingNavBar {
    public interface Listener {
        void onTabSelected(int index);
    }

    private final Context context;
    private final FrameLayout container;
    private final View indicator;
    private final LinearLayout tabLibrary;
    private final LinearLayout tabSettings;
    private final ImageView iconLibrary;
    private final ImageView iconSettings;
    private final TextView labelLibrary;
    private final TextView labelSettings;

    private ThemePalette palette;
    private int selectedTab = 0;

    public FloatingNavBar(Context context, Listener listener) {
        this.context = context;
        container = new FrameLayout(context);
        int pad = UiUtil.dp(context, 4);
        container.setPadding(pad, pad, pad, pad);
        container.setElevation(UiUtil.dpf(context, 6f));

        indicator = new View(context);
        FrameLayout.LayoutParams indLp = new FrameLayout.LayoutParams(
                0, UiUtil.dp(context, 48), Gravity.CENTER_VERTICAL);
        container.addView(indicator, indLp);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        iconLibrary = new ImageView(context);
        labelLibrary = new TextView(context);
        tabLibrary = buildTab(R.string.nav_library, R.drawable.ic_library, iconLibrary, labelLibrary);
        tabLibrary.setOnClickListener(v -> {
            select(0, true);
            UiUtil.hapticTick(v);
            listener.onTabSelected(0);
        });

        iconSettings = new ImageView(context);
        labelSettings = new TextView(context);
        tabSettings = buildTab(R.string.nav_settings, R.drawable.ic_settings, iconSettings, labelSettings);
        tabSettings.setOnClickListener(v -> {
            select(1, true);
            UiUtil.hapticTick(v);
            listener.onTabSelected(1);
        });

        row.addView(tabLibrary, new LinearLayout.LayoutParams(0, UiUtil.dp(context, 48), 1f));
        row.addView(tabSettings, new LinearLayout.LayoutParams(0, UiUtil.dp(context, 48), 1f));
        container.addView(row, new FrameLayout.LayoutParams(
                -1, UiUtil.dp(context, 48), Gravity.CENTER_VERTICAL));

        container.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int innerW = Math.max(0, (r - l) - container.getPaddingLeft() - container.getPaddingRight());
            int tabW = innerW / 2;
            if (tabW > 0 && indicator.getLayoutParams().width != tabW) {
                indicator.getLayoutParams().width = tabW;
                indicator.requestLayout();
                indicator.setTranslationX(selectedTab * tabW);
            }
        });
    }

    private LinearLayout buildTab(int labelRes, int iconRes, ImageView icon, TextView label) {
        LinearLayout tab = new LinearLayout(context);
        tab.setOrientation(LinearLayout.HORIZONTAL);
        tab.setGravity(Gravity.CENTER);
        tab.setClickable(true);
        tab.setFocusable(true);

        icon.setImageResource(iconRes);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 20), UiUtil.dp(context, 20));
        iconLp.setMarginEnd(UiUtil.dp(context, 6));
        tab.addView(icon, iconLp);

        label.setText(labelRes);
        label.setTextSize(14);
        label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tab.addView(label);
        return tab;
    }

    public View getView() {
        return container;
    }

    public void select(int index, boolean animate) {
        selectedTab = index == 1 ? 1 : 0;
        int innerW = Math.max(0, container.getWidth() - container.getPaddingLeft() - container.getPaddingRight());
        float targetX = selectedTab * (innerW / 2f);
        if (innerW > 0) {
            if (!animate || !UiUtil.animationsEnabled()) {
                indicator.setTranslationX(targetX);
            } else {
                SpringAnimation anim = new SpringAnimation(indicator, DynamicAnimation.TRANSLATION_X, targetX);
                anim.getSpring().setDampingRatio(0.84f).setStiffness(420f);
                anim.start();
            }
        }
        updateTabColors();
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        container.setBackground(UiUtil.roundedStroke(
                context, palette.surfaceElevated, palette.outlineSubtle, 1f, 28f));
        indicator.setBackground(UiUtil.rounded(context, palette.surfaceAccentTint, 24f));
        updateTabColors();
    }

    private void updateTabColors() {
        if (palette == null) return;
        int libColor = selectedTab == 0 ? palette.primary : palette.inkSecondary;
        int setColor = selectedTab == 1 ? palette.primary : palette.inkSecondary;
        UiUtil.tintIcon(iconLibrary, R.drawable.ic_library, libColor);
        labelLibrary.setTextColor(libColor);
        UiUtil.tintIcon(iconSettings, R.drawable.ic_settings, setColor);
        labelSettings.setTextColor(setColor);
    }
}

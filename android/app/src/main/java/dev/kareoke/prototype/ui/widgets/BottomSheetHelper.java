package dev.kareoke.prototype.ui.widgets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;

/**
 * Builds consistent Morandi-themed Material 3 modal bottom sheets with top drag handles.
 */
public final class BottomSheetHelper {
    private BottomSheetHelper() {}

    public static BottomSheetDialog create(Context context, ThemePalette palette,
                                           View body, float dimAmount) {
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        LinearLayout shell = new LinearLayout(context);
        shell.setOrientation(LinearLayout.VERTICAL);

        float r = UiUtil.dpf(context, 28f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.surface);
        bg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        shell.setBackground(bg);

        shell.setPadding(UiUtil.dp(context, 20), UiUtil.dp(context, 10),
                UiUtil.dp(context, 20), UiUtil.dp(context, 24));

        View handle = new View(context);
        handle.setBackground(UiUtil.rounded(context, palette.withAlpha(palette.inkMuted, 90), 2));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 36), UiUtil.dp(context, 4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = UiUtil.dp(context, 14);
        shell.addView(handle, handleLp);

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        dialog.setContentView(shell);
        dialog.setOnShowListener(d -> {
            Window w = dialog.getWindow();
            if (w != null) w.setDimAmount(dimAmount);
            View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                sheet.setBackgroundColor(android.graphics.Color.TRANSPARENT);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                behavior.setSkipCollapsed(true);
            }
        });
        return dialog;
    }
}

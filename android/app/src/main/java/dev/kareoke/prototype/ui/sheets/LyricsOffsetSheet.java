package dev.kareoke.prototype.ui.sheets;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import java.util.Locale;

/**
 * Light-dimmed lyrics offset bottom sheet allowing live sync adjustments while singing.
 */
public final class LyricsOffsetSheet {
    public interface Listener {
        void onAdjustOffset(long deltaMs);
    }

    private LyricsOffsetSheet() {}

    public static void show(Context context, ThemePalette palette, long currentOffsetMs,
                            Listener listener) {
        final long[] offset = {currentOffsetMs};
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(context, 14));

        TextView title = new TextView(context);
        title.setText(R.string.lyrics_offset_sheet_title);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView valueView = new TextView(context);
        valueView.setTextSize(17);
        valueView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        valueView.setFontFeatureSettings("tnum");
        valueView.setTextColor(palette.primary);
        header.addView(valueView);
        body.addView(header);

        Runnable refresh = () -> {
            double sec = offset[0] / 1000.0;
            String sign = offset[0] > 0 ? "+" : "";
            valueView.setText(context.getString(R.string.lyrics_offset_val_fmt, sign, sec));
        };
        refresh.run();

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        long[] deltas = {-500L, -100L, 0L, 100L, 500L};
        String[] labels = {"−0.5s", "−0.1s", context.getString(R.string.lyrics_offset_zero), "+0.1s", "+0.5s"};

        for (int i = 0; i < deltas.length; i++) {
            long delta = deltas[i];
            boolean isZero = delta == 0L;
            TextView btn = new TextView(context);
            btn.setText(labels[i]);
            btn.setTextSize(13.5f);
            btn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            btn.setGravity(Gravity.CENTER);
            btn.setTextColor(isZero ? palette.primary : palette.ink);
            btn.setBackground(UiUtil.rippleRounded(
                    context, isZero ? palette.surfaceAccentTint : palette.surfaceVariant, palette.ripple, 14f));
            UiUtil.attachSpringPress(btn);
            btn.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                long actualDelta = isZero ? -offset[0] : delta;
                if (actualDelta == 0L) return;
                offset[0] = Math.max(-30_000L, Math.min(30_000L, offset[0] + actualDelta));
                refresh.run();
                listener.onAdjustOffset(actualDelta);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 44), 1f);
            if (i < deltas.length - 1) lp.setMarginEnd(UiUtil.dp(context, 6));
            row.addView(btn, lp);
        }
        body.addView(row);

        TextView tip = new TextView(context);
        tip.setText(R.string.lyrics_offset_tip);
        tip.setTextSize(12.5f);
        tip.setTextColor(palette.inkMuted);
        tip.setPadding(0, UiUtil.dp(context, 12), 0, 0);
        body.addView(tip);

        BottomSheetDialog dialog = BottomSheetHelper.create(context, palette, body, 0.26f);
        dialog.show();
    }
}

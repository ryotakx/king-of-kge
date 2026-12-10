package dev.kareoke.prototype.ui.practice;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import dev.kareoke.prototype.LrcParser;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import java.util.ArrayList;
import java.util.List;

/**
 * RecyclerView adapter for timed LRC lines (with optional romaji) and plain-text lyrics.
 * Uses a constant text size and alpha focus transitions; bold text is measured at its actual width.
 */
public final class LyricsAdapter extends RecyclerView.Adapter<LyricsAdapter.Holder> {
    public interface Listener {
        void onLineClicked(int index);
        void onLineLongClicked(int index);
    }

    private static final String PAYLOAD_FOCUS = "focus";

    private final Listener listener;
    private final List<LrcParser.Line> timedLines = new ArrayList<>();
    private final List<String> plainLines = new ArrayList<>();
    private RomajiTextHelper.Assets romajiAssets;
    private boolean showRomaji = true;
    private ThemePalette palette;

    private int currentIndex = -1;
    private int rangeStart = -1;
    private int rangeEnd = -1;
    private long activeLoopStartMs = -1;
    private long activeLoopEndMs = -1;
    private boolean activeLoopEnabled = false;

    public LyricsAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setData(List<LrcParser.Line> timed, List<String> plain,
                        RomajiTextHelper.Assets romajiAssets, boolean showRomaji) {
        timedLines.clear();
        if (timed != null) timedLines.addAll(timed);
        plainLines.clear();
        if (plain != null) plainLines.addAll(plain);
        this.romajiAssets = romajiAssets;
        this.showRomaji = showRomaji;
        this.currentIndex = -1;
        this.rangeStart = -1;
        this.rangeEnd = -1;
        notifyDataSetChanged();
    }

    public void setShowRomaji(boolean showRomaji) {
        if (this.showRomaji == showRomaji) return;
        this.showRomaji = showRomaji;
        notifyDataSetChanged();
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        notifyDataSetChanged();
    }

    public void setCurrentIndex(int index) {
        if (this.currentIndex == index) return;
        int old = this.currentIndex;
        this.currentIndex = index;
        if (old >= 0) {
            for (int i = Math.max(0, old - 1); i <= Math.min(getItemCount() - 1, old + 1); i++) {
                notifyItemChanged(i, PAYLOAD_FOCUS);
            }
        }
        if (index >= 0) {
            for (int i = Math.max(0, index - 1); i <= Math.min(getItemCount() - 1, index + 1); i++) {
                if (old < 0 || Math.abs(i - old) > 1) {
                    notifyItemChanged(i, PAYLOAD_FOCUS);
                }
            }
        }
    }

    public void setSelectionRange(int start, int end) {
        this.rangeStart = start;
        this.rangeEnd = end;
        notifyDataSetChanged();
    }

    public void setActiveLoopMs(long startMs, long endMs, boolean enabled) {
        if (this.activeLoopStartMs == startMs
                && this.activeLoopEndMs == endMs
                && this.activeLoopEnabled == enabled) {
            return;
        }
        this.activeLoopStartMs = startMs;
        this.activeLoopEndMs = endMs;
        this.activeLoopEnabled = enabled;
        notifyDataSetChanged();
    }

    public boolean isTimedMode() {
        return !timedLines.isEmpty();
    }

    @Override public int getItemCount() {
        return !timedLines.isEmpty() ? timedLines.size() : plainLines.size();
    }

    @NonNull @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        Context ctx = parent.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiUtil.dp(ctx, 10), UiUtil.dp(ctx, 11),
                UiUtil.dp(ctx, 14), UiUtil.dp(ctx, 11));
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(-1, -2);
        lp.bottomMargin = UiUtil.dp(ctx, 4);
        row.setLayoutParams(lp);
        return new Holder(row);
    }

    @Override public void onBindViewHolder(@NonNull Holder h, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_FOCUS) && !timedLines.isEmpty()) {
            applyFocusStyle(h, position, true);
            return;
        }
        onBindViewHolder(h, position);
    }

    /** Returns true when a recycled or freshly bound row must rebuild its background and loop-bar drawables. */
    public static boolean needsBackgroundRebind(int cachedSelectionState, boolean inSelection,
                                                ThemePalette cachedPalette, ThemePalette currentPalette) {
        int targetState = inSelection ? 1 : 0;
        return cachedSelectionState != targetState || cachedPalette != currentPalette;
    }

    @Override public void onBindViewHolder(@NonNull Holder h, int position) {
        if (palette == null) return;
        Context ctx = h.row.getContext();

        if (timedLines.isEmpty()) {
            h.text.animate().cancel();
            h.text.setAlpha(1f);
            h.text.setScaleX(1f);
            h.text.setScaleY(1f);
            h.loopBar.setVisibility(View.INVISIBLE);
            h.row.setBackground(null);
            h.cachedSelectionState = -1;
            h.cachedPalette = null;
            h.text.setText(RomajiTextHelper.formatLine(ctx, plainLines.get(position),
                    romajiAssets, showRomaji, palette.inkSecondary));
            h.text.setTextSize(17);
            h.text.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
            h.text.setTextColor(palette.inkSecondary);
            h.row.setOnClickListener(null);
            h.row.setOnLongClickListener(null);
            return;
        }

        LrcParser.Line line = timedLines.get(position);
        boolean inSelection = rangeStart >= 0 && rangeEnd >= rangeStart
                && position >= rangeStart && position <= rangeEnd;

        boolean inActiveLoop = activeLoopEnabled && activeLoopStartMs >= 0
                && activeLoopEndMs > activeLoopStartMs
                && line.timeMs >= activeLoopStartMs - 150
                && line.timeMs < activeLoopEndMs - 80;

        if (needsBackgroundRebind(h.cachedSelectionState, inSelection, h.cachedPalette, palette)) {
            h.cachedSelectionState = inSelection ? 1 : 0;
            h.cachedPalette = palette;
            h.row.setBackground(UiUtil.rippleRounded(
                    ctx, inSelection ? palette.surfaceAccentTint : 0x00000000, palette.ripple, 14f));
            h.loopBar.setBackground(UiUtil.rounded(ctx, palette.primary, 2f));
        }

        h.loopBar.setVisibility(inActiveLoop || inSelection ? View.VISIBLE : View.INVISIBLE);

        CharSequence display = RomajiTextHelper.formatLine(ctx, line.text, romajiAssets, showRomaji, palette.ink);
        h.text.setText(display);
        h.text.setTextSize(19f);
        applyFocusStyle(h, position, false);

        h.row.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onLineClicked(h.getBindingAdapterPosition());
        });
        h.row.setOnLongClickListener(v -> {
            UiUtil.hapticConfirm(v);
            listener.onLineLongClicked(h.getBindingAdapterPosition());
            return true;
        });
    }

    private void applyFocusStyle(Holder h, int position, boolean animate) {
        if (palette == null || position < 0 || position >= timedLines.size()) return;
        boolean isCurrent = position == currentIndex;
        boolean isAdjacent = currentIndex >= 0 && Math.abs(position - currentIndex) == 1;
        boolean inSelection = rangeStart >= 0 && rangeEnd >= rangeStart
                && position >= rangeStart && position <= rangeEnd;

        h.text.setTypeface(Typeface.DEFAULT, isCurrent ? Typeface.BOLD : Typeface.NORMAL);
        h.text.setTextColor((isCurrent || inSelection) ? palette.primary : palette.ink);

        float targetAlpha = (isCurrent || inSelection) ? 1.0f : (isAdjacent ? 0.66f : 0.40f);

        h.text.animate().cancel();
        h.text.setPivotX(0f);
        h.text.setPivotY(h.text.getHeight() > 0 ? h.text.getHeight() / 2f : 0f);

        if (!animate || !UiUtil.animationsEnabled()) {
            h.text.setAlpha(targetAlpha);
        } else {
            h.text.animate()
                    .alpha(targetAlpha)
                    .setDuration(190)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout row;
        final View loopBar;
        final TextView text;
        int cachedSelectionState = -1;
        ThemePalette cachedPalette;

        Holder(@NonNull LinearLayout row) {
            super(row);
            this.row = row;
            Context ctx = row.getContext();

            loopBar = new View(ctx);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    UiUtil.dp(ctx, 3f), UiUtil.dp(ctx, 22));
            barLp.setMarginEnd(UiUtil.dp(ctx, 10));
            row.addView(loopBar, barLp);

            text = new TextView(ctx);
            text.setLineSpacing(UiUtil.dpf(ctx, 4f), 1.0f);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        }
    }
}

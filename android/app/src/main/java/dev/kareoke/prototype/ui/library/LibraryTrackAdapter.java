package dev.kareoke.prototype.ui.library;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import dev.kareoke.prototype.LibraryRepository;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.TrackEntity;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.WaveformBarsView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * RecyclerView adapter for Morandi card-style library tracks with status badges.
 */
public final class LibraryTrackAdapter extends RecyclerView.Adapter<LibraryTrackAdapter.Holder> {
    public interface Listener {
        void onTrackClick(TrackEntity track);
        void onTrackMore(TrackEntity track);
    }

    private final Listener listener;
    private final List<LibraryRepository.TrackListItem> items = new ArrayList<>();
    private ThemePalette palette;
    private String currentTrackId;
    private boolean playing;

    public LibraryTrackAdapter(Listener listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    public void submit(List<LibraryRepository.TrackListItem> next,
                       String currentTrackId, boolean playing, ThemePalette palette) {
        this.palette = palette;
        final String prevId = this.currentTrackId;
        final boolean prevPlaying = this.playing;
        this.currentTrackId = currentTrackId;
        this.playing = playing;

        List<LibraryRepository.TrackListItem> safeNext = next == null
                ? new ArrayList<>() : new ArrayList<>(next);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return items.size(); }
            @Override public int getNewListSize() { return safeNext.size(); }
            @Override public boolean areItemsTheSame(int oldPos, int newPos) {
                return items.get(oldPos).track.id.equals(safeNext.get(newPos).track.id);
            }
            @Override public boolean areContentsTheSame(int oldPos, int newPos) {
                LibraryRepository.TrackListItem a = items.get(oldPos);
                LibraryRepository.TrackListItem b = safeNext.get(newPos);
                boolean aCur = Objects.equals(a.track.id, prevId);
                boolean bCur = Objects.equals(b.track.id, currentTrackId);
                if (aCur != bCur) return false;
                if (bCur && prevPlaying != playing) return false;
                return Objects.equals(a.track.title, b.track.title)
                        && Objects.equals(a.track.artist, b.track.artist)
                        && a.hasAccompaniment == b.hasAccompaniment
                        && a.hasLyrics == b.hasLyrics
                        && a.generatingPercent == b.generatingPercent
                        && a.accompanimentFailed == b.accompanimentFailed
                        && Math.rint(a.semitones) == Math.rint(b.semitones)
                        && Math.abs(a.speed - b.speed) < 0.005
                        && a.loopEnabled == b.loopEnabled;
            }
        });
        items.clear();
        items.addAll(safeNext);
        diff.dispatchUpdatesTo(this);
    }

    public void updateThemeAndPlayback(String currentTrackId, boolean playing, ThemePalette palette) {
        this.currentTrackId = currentTrackId;
        this.playing = playing;
        this.palette = palette;
        notifyDataSetChanged();
    }

    @Override public long getItemId(int position) {
        return items.get(position).track.id.hashCode();
    }

    @Override public int getItemCount() {
        return items.size();
    }

    @NonNull @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        Context ctx = parent.getContext();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(UiUtil.dp(ctx, 14), UiUtil.dp(ctx, 13),
                UiUtil.dp(ctx, 8), UiUtil.dp(ctx, 13));
        card.setMinimumHeight(UiUtil.dp(ctx, 68));
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(-1, -2);
        lp.bottomMargin = UiUtil.dp(ctx, 8);
        card.setLayoutParams(lp);
        UiUtil.attachSpringPress(card);
        return new Holder(card);
    }

    @Override public void onBindViewHolder(@NonNull Holder h, int position) {
        if (palette == null) return;
        LibraryRepository.TrackListItem item = items.get(position);
        TrackEntity track = item.track;
        boolean isCurrent = Objects.equals(track.id, currentTrackId);

        h.card.setBackground(UiUtil.rippleRounded(
                h.card.getContext(),
                isCurrent ? palette.surfaceAccentTint : palette.surface,
                palette.ripple,
                18f));
        h.accentBar.setVisibility(isCurrent ? View.VISIBLE : View.GONE);
        h.accentBar.setBackground(UiUtil.rounded(h.card.getContext(), palette.primary, 2));

        h.waveform.setVisibility(isCurrent ? View.VISIBLE : View.GONE);
        h.waveform.setColor(palette.primary);
        h.waveform.setPlaying(isCurrent && playing);

        h.title.setText(track.title);
        h.title.setTextColor(isCurrent ? palette.primary : palette.ink);

        String duration = UiUtil.formatDuration(track.durationFrames, track.sampleRate);
        String artist = track.artist == null || track.artist.isBlank() ? "" : track.artist + " · ";
        h.subtitle.setText(artist + duration);
        h.subtitle.setTextColor(palette.inkSecondary);

        Context ctx = h.card.getContext();
        h.badgesRow.removeAllViews();
        if (item.hasAccompaniment) {
            addBadge(h.badgesRow, ctx.getString(R.string.badge_accompaniment), palette.surfaceAccentTint, palette.primary);
        } else if (item.generatingPercent >= 0 && item.generatingPercent < 100) {
            addBadge(h.badgesRow, ctx.getString(R.string.badge_accompaniment_generating, item.generatingPercent),
                    palette.surfaceAccentTint, palette.primary);
        } else if (item.accompanimentFailed) {
            addBadge(h.badgesRow, ctx.getString(R.string.badge_accompaniment_failed),
                    palette.dangerTint, palette.danger);
        }
        if (item.hasLyrics) {
            addBadge(h.badgesRow, ctx.getString(R.string.badge_lyrics), palette.surfaceVariant, palette.inkSecondary);
        }
        String tuned = UiUtil.formatTrackBadgeSummary(ctx, item.semitones, item.speed);
        if (!tuned.isEmpty()) {
            addBadge(h.badgesRow, tuned, palette.surfaceVariant, palette.inkSecondary);
        }
        if (item.loopEnabled) {
            addBadge(h.badgesRow, "AB", palette.surfaceVariant, palette.primary);
        }
        h.badgesRow.setVisibility(h.badgesRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);

        UiUtil.tintIcon(h.moreBtn, R.drawable.ic_more, palette.inkMuted);
        h.moreBtn.setBackground(UiUtil.rippleRounded(
                h.moreBtn.getContext(), 0x00000000, palette.ripple, 20f));
        h.moreBtn.setContentDescription(ctx.getString(R.string.track_more_desc, track.title));

        h.card.setContentDescription(isCurrent ? ctx.getString(R.string.track_current_desc, track.title) : track.title);
        h.card.setOnClickListener(v -> listener.onTrackClick(track));
        h.moreBtn.setOnClickListener(v -> listener.onTrackMore(track));
    }

    private void addBadge(LinearLayout row, String label, int bg, int fg) {
        Context ctx = row.getContext();
        TextView badge = new TextView(ctx);
        badge.setText(label);
        badge.setTextSize(11);
        badge.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        badge.setTextColor(fg);
        badge.setBackground(UiUtil.rounded(ctx, bg, 8));
        badge.setPadding(UiUtil.dp(ctx, 7), UiUtil.dp(ctx, 2),
                UiUtil.dp(ctx, 7), UiUtil.dp(ctx, 2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(UiUtil.dp(ctx, 5));
        row.addView(badge, lp);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final View accentBar;
        final WaveformBarsView waveform;
        final TextView title;
        final TextView subtitle;
        final LinearLayout badgesRow;
        final ImageView moreBtn;

        Holder(@NonNull LinearLayout card) {
            super(card);
            this.card = card;
            Context ctx = card.getContext();

            accentBar = new View(ctx);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    UiUtil.dp(ctx, 3.5f), UiUtil.dp(ctx, 28));
            barLp.setMarginEnd(UiUtil.dp(ctx, 10));
            card.addView(accentBar, barLp);

            waveform = new WaveformBarsView(ctx);
            LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(
                    UiUtil.dp(ctx, 18), UiUtil.dp(ctx, 16));
            waveLp.setMarginEnd(UiUtil.dp(ctx, 10));
            card.addView(waveform, waveLp);

            LinearLayout infoCol = new LinearLayout(ctx);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            title = new TextView(ctx);
            title.setTextSize(16);
            title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(title);

            LinearLayout metaRow = new LinearLayout(ctx);
            metaRow.setOrientation(LinearLayout.HORIZONTAL);
            metaRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
            metaLp.topMargin = UiUtil.dp(ctx, 4);

            subtitle = new TextView(ctx);
            subtitle.setTextSize(13);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            metaRow.addView(subtitle, new LinearLayout.LayoutParams(0, -2, 1f));

            badgesRow = new LinearLayout(ctx);
            badgesRow.setOrientation(LinearLayout.HORIZONTAL);
            badgesRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams badgesLp = new LinearLayout.LayoutParams(-2, -2);
            badgesLp.setMarginStart(UiUtil.dp(ctx, 8));
            metaRow.addView(badgesRow, badgesLp);

            infoCol.addView(metaRow, metaLp);
            card.addView(infoCol, new LinearLayout.LayoutParams(0, -2, 1f));

            moreBtn = new ImageView(ctx);
            moreBtn.setScaleType(ImageView.ScaleType.CENTER);
            int size = UiUtil.dp(ctx, 40);
            LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(size, size);
            moreLp.setMarginStart(UiUtil.dp(ctx, 4));
            card.addView(moreBtn, moreLp);
        }
    }
}

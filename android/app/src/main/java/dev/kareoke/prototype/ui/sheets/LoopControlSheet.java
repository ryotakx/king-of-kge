package dev.kareoke.prototype.ui.sheets;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import java.util.function.LongSupplier;

/**
 * Unified AB loop anchor, 0.05s fine-tuning, and L/G/N preparation parameter bottom sheet.
 */
public final class LoopControlSheet {
    public interface Listener {
        void onMarkersUpdated(long loopA, long loopB, boolean keepLoopRunning);
        void onLoopCurrentLyric();
        void onPickLyricsRange();
        void onApplyLoop(long loopA, long loopB, double leadSec, double gapSec, int rounds);
        void onExitLoop();
        void onPrepChanged(double leadSec, double gapSec, int rounds);
        default void onTogglePlayPause() {}
    }

    private static final double[] LEAD_OPTIONS = {0.0, 0.5, 1.0, 2.0, 3.0};
    private static final double[] GAP_OPTIONS = {0.0, 1.0, 2.0, 3.0, 5.0};
    private static final int[] ROUND_OPTIONS = {0, 3, 5, 10};

    private final Context context;
    private final ThemePalette palette;
    private final Listener listener;
    private final long durationFrames;
    private final int sampleRate;
    private final LongSupplier positionSupplier;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private long loopA;
    private long loopB;
    private boolean loopEnabled;
    private boolean playing;
    private double leadSec;
    private double gapSec;
    private int rounds;

    private final ImageView miniPlayBtn;
    private final TextView aTimeView;
    private final TextView bTimeView;
    private final TextView hintView;
    private final TextView[] leadChips = new TextView[LEAD_OPTIONS.length];
    private final TextView[] gapChips = new TextView[GAP_OPTIONS.length];
    private final TextView[] roundChips = new TextView[ROUND_OPTIONS.length];
    private final TextView roundValueView;
    private final Button primaryBtn;
    private BottomSheetDialog dialog;

    private LoopControlSheet(Context context, ThemePalette palette,
                             long durationFrames, int sampleRate, LongSupplier positionSupplier,
                             long loopA, long loopB, boolean loopEnabled, boolean playing,
                             double leadSec, double gapSec, int rounds,
                             Listener listener) {
        this.context = context;
        this.palette = palette;
        this.durationFrames = Math.max(0, durationFrames);
        this.sampleRate = sampleRate > 0 ? sampleRate : 44_100;
        this.positionSupplier = positionSupplier;
        this.loopA = loopA;
        this.loopB = loopB;
        this.loopEnabled = loopEnabled;
        this.playing = playing;
        this.leadSec = Math.max(0.0, Math.min(3.0, leadSec));
        this.gapSec = Math.max(0.0, Math.min(5.0, gapSec));
        this.rounds = Math.max(0, rounds);
        this.listener = listener;

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(context, 12));

        TextView title = new TextView(context);
        title.setText(R.string.loop_sheet_title);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        miniPlayBtn = new ImageView(context);
        miniPlayBtn.setScaleType(ImageView.ScaleType.CENTER);
        miniPlayBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 18f));
        miniPlayBtn.setContentDescription(context.getString(R.string.cd_play_pause));
        miniPlayBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onTogglePlayPause();
        });
        UiUtil.attachSpringPress(miniPlayBtn);
        header.addView(miniPlayBtn, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 36), UiUtil.dp(context, 36)));
        body.addView(header);

        // Side-by-side A and B anchor cards
        LinearLayout cardsRow = new LinearLayout(context);
        cardsRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout cardA = createAnchorCard(true);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, -2, 1f);
        aLp.setMarginEnd(UiUtil.dp(context, 6));
        cardsRow.addView(cardA, aLp);

        LinearLayout cardB = createAnchorCard(false);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, -2, 1f);
        bLp.setMarginStart(UiUtil.dp(context, 6));
        cardsRow.addView(cardB, bLp);
        body.addView(cardsRow);

        aTimeView = (TextView) cardA.getTag();
        bTimeView = (TextView) cardB.getTag();

        hintView = new TextView(context);
        hintView.setTextSize(12.5f);
        hintView.setTextColor(palette.inkSecondary);
        hintView.setPadding(UiUtil.dp(context, 4), UiUtil.dp(context, 8),
                UiUtil.dp(context, 4), UiUtil.dp(context, 8));
        body.addView(hintView);

        // Quick lyric shortcuts
        LinearLayout lyricRow = new LinearLayout(context);
        lyricRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView curLineBtn = actionPill(context.getString(R.string.loop_current_lyric));
        curLineBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            dialog.dismiss();
            listener.onLoopCurrentLyric();
        });
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 42), 1f);
        clLp.setMarginEnd(UiUtil.dp(context, 8));
        lyricRow.addView(curLineBtn, clLp);

        TextView pickRangeBtn = actionPill(context.getString(R.string.loop_pick_lyrics));
        pickRangeBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            dialog.dismiss();
            listener.onPickLyricsRange();
        });
        lyricRow.addView(pickRangeBtn, new LinearLayout.LayoutParams(0, UiUtil.dp(context, 42), 1f));
        body.addView(lyricRow);

        // Preparation parameters card (L, G, N)
        LinearLayout prepCard = new LinearLayout(context);
        prepCard.setOrientation(LinearLayout.VERTICAL);
        prepCard.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 20f));
        prepCard.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 12),
                UiUtil.dp(context, 14), UiUtil.dp(context, 12));
        LinearLayout.LayoutParams prepLp = new LinearLayout.LayoutParams(-1, -2);
        prepLp.topMargin = UiUtil.dp(context, 12);

        prepCard.addView(sectionLabel(context.getString(R.string.loop_lead_label)));
        LinearLayout leadRow = new LinearLayout(context);
        leadRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < LEAD_OPTIONS.length; i++) {
            double val = LEAD_OPTIONS[i];
            String text = val == Math.rint(val) ? ((int) val) + "s" : val + "s";
            TextView chip = smallChip(text);
            chip.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                this.leadSec = val;
                syncChips();
                notifyPrepOrReapply();
            });
            leadChips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 34), 1f);
            if (i < LEAD_OPTIONS.length - 1) lp.setMarginEnd(UiUtil.dp(context, 6));
            leadRow.addView(chip, lp);
        }
        prepCard.addView(leadRow);

        TextView gapLabel = sectionLabel(context.getString(R.string.loop_gap_label));
        gapLabel.setPadding(0, UiUtil.dp(context, 10), 0, UiUtil.dp(context, 6));
        prepCard.addView(gapLabel);
        LinearLayout gapRow = new LinearLayout(context);
        gapRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < GAP_OPTIONS.length; i++) {
            double val = GAP_OPTIONS[i];
            TextView chip = smallChip(((int) val) + "s");
            chip.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                this.gapSec = val;
                syncChips();
                notifyPrepOrReapply();
            });
            gapChips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 34), 1f);
            if (i < GAP_OPTIONS.length - 1) lp.setMarginEnd(UiUtil.dp(context, 6));
            gapRow.addView(chip, lp);
        }
        prepCard.addView(gapRow);

        LinearLayout roundHeader = new LinearLayout(context);
        roundHeader.setOrientation(LinearLayout.HORIZONTAL);
        roundHeader.setGravity(Gravity.CENTER_VERTICAL);
        roundHeader.setPadding(0, UiUtil.dp(context, 10), 0, UiUtil.dp(context, 6));
        TextView rTitle = new TextView(context);
        rTitle.setText(R.string.loop_rounds_label);
        rTitle.setTextSize(12.5f);
        rTitle.setTextColor(palette.inkSecondary);
        roundHeader.addView(rTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        roundValueView = new TextView(context);
        roundValueView.setTextSize(13);
        roundValueView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        roundValueView.setTextColor(palette.primary);
        roundValueView.setFontFeatureSettings("tnum");
        roundHeader.addView(roundValueView);
        prepCard.addView(roundHeader);

        LinearLayout roundsRow = new LinearLayout(context);
        roundsRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < ROUND_OPTIONS.length; i++) {
            int val = ROUND_OPTIONS[i];
            TextView chip = smallChip(val == 0 ? "∞" : context.getString(R.string.loop_round_chip, val));
            chip.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                this.rounds = val;
                syncChips();
                notifyPrepOrReapply();
            });
            roundChips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 34), 1f);
            lp.setMarginEnd(UiUtil.dp(context, 6));
            roundsRow.addView(chip, lp);
        }
        TextView decR = smallChip("−");
        decR.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            this.rounds = Math.max(0, this.rounds - 1);
            syncChips();
            notifyPrepOrReapply();
        });
        LinearLayout.LayoutParams decLp = new LinearLayout.LayoutParams(UiUtil.dp(context, 38), UiUtil.dp(context, 34));
        decLp.setMarginEnd(UiUtil.dp(context, 6));
        roundsRow.addView(decR, decLp);

        TextView incR = smallChip("+");
        incR.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            this.rounds = Math.min(99, this.rounds + 1);
            syncChips();
            notifyPrepOrReapply();
        });
        roundsRow.addView(incR, new LinearLayout.LayoutParams(UiUtil.dp(context, 38), UiUtil.dp(context, 34)));

        prepCard.addView(roundsRow);
        body.addView(prepCard, prepLp);

        // Primary CTA button
        primaryBtn = new Button(context);
        primaryBtn.setAllCaps(false);
        primaryBtn.setTextSize(15);
        primaryBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        primaryBtn.setStateListAnimator(null);
        primaryBtn.setMinHeight(UiUtil.dp(context, 48));
        primaryBtn.setOnClickListener(v -> {
            UiUtil.hapticConfirm(v);
            if (this.loopEnabled) {
                this.loopEnabled = false;
                listener.onExitLoop();
                dialog.dismiss();
            } else {
                if (!hasValidBounds()) {
                    hintView.setText(R.string.loop_hint_invalid_apply);
                    hintView.setTextColor(palette.danger);
                    return;
                }
                this.loopEnabled = true;
                listener.onApplyLoop(this.loopA, this.loopB, this.leadSec, this.gapSec, this.rounds);
                dialog.dismiss();
            }
        });
        UiUtil.attachSpringPress(primaryBtn);
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(-1, -2);
        ctaLp.topMargin = UiUtil.dp(context, 14);
        body.addView(primaryBtn, ctaLp);

        dialog = BottomSheetHelper.create(context, palette, body, 0.38f);
        dialog.setOnDismissListener(d -> handler.removeCallbacksAndMessages(null));
        syncBoundsUi();
        syncChips();
        updatePlayState(playing);
    }

    public static LoopControlSheet show(Context context, ThemePalette palette,
                                        long durationFrames, int sampleRate, LongSupplier positionSupplier,
                                        long loopA, long loopB, boolean loopEnabled, boolean playing,
                                        double leadSec, double gapSec, int rounds,
                                        Listener listener) {
        LoopControlSheet sheet = new LoopControlSheet(context, palette, durationFrames, sampleRate,
                positionSupplier, loopA, loopB, loopEnabled, playing, leadSec, gapSec, rounds, listener);
        sheet.dialog.show();
        return sheet;
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void dismiss() {
        if (dialog.isShowing()) dialog.dismiss();
    }

    public void updatePlayState(boolean playing) {
        this.playing = playing;
        UiUtil.tintIcon(miniPlayBtn, playing ? R.drawable.ic_pause : R.drawable.ic_play, palette.ink);
    }

    private long currentPosition() {
        if (positionSupplier == null) return 0L;
        return Math.max(0L, Math.min(durationFrames > 0 ? durationFrames : Long.MAX_VALUE,
                positionSupplier.getAsLong()));
    }

    private LinearLayout createAnchorCard(boolean isStart) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 18f));
        card.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 12),
                UiUtil.dp(context, 12), UiUtil.dp(context, 12));

        TextView label = new TextView(context);
        label.setText(isStart ? R.string.loop_start_label : R.string.loop_end_label);
        label.setTextSize(12);
        label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        label.setTextColor(palette.primary);
        card.addView(label);

        TextView timeTv = new TextView(context);
        timeTv.setTextSize(18);
        timeTv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        timeTv.setFontFeatureSettings("tnum");
        timeTv.setTextColor(palette.ink);
        timeTv.setPadding(0, UiUtil.dp(context, 4), 0, UiUtil.dp(context, 8));
        card.addView(timeTv);
        card.setTag(timeTv);

        TextView setHere = smallChip(context.getString(R.string.loop_set_here));
        setHere.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            long pos = currentPosition();
            if (isStart) loopA = pos;
            else loopB = pos;
            if (loopEnabled && hasValidBounds()) {
                listener.onApplyLoop(loopA, loopB, leadSec, gapSec, rounds);
            } else {
                loopEnabled = false;
                listener.onMarkersUpdated(loopA, loopB, false);
            }
            syncBoundsUi();
        });
        card.addView(setHere, new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 34)));

        LinearLayout nudgeRow = new LinearLayout(context);
        nudgeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams nrLp = new LinearLayout.LayoutParams(-1, -2);
        nrLp.topMargin = UiUtil.dp(context, 6);

        TextView minus = smallChip("−0.05s");
        attachRepeatNudge(minus, isStart, -1);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 32), 1f);
        mLp.setMarginEnd(UiUtil.dp(context, 4));
        nudgeRow.addView(minus, mLp);

        TextView plus = smallChip("+0.05s");
        attachRepeatNudge(plus, isStart, 1);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, UiUtil.dp(context, 32), 1f);
        pLp.setMarginStart(UiUtil.dp(context, 4));
        nudgeRow.addView(plus, pLp);

        card.addView(nudgeRow, nrLp);
        return card;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachRepeatNudge(View btn, boolean isStart, int direction) {
        final Runnable repeater = new Runnable() {
            @Override public void run() {
                nudgeMarker(isStart, direction);
                handler.postDelayed(this, 90L);
            }
        };
        btn.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                UiUtil.hapticTick(v);
                nudgeMarker(isStart, direction);
                handler.postDelayed(repeater, 340L);
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(repeater);
                v.performClick();
                return true;
            }
            return false;
        });
    }

    private void nudgeMarker(boolean isStart, int direction) {
        long stepFrames = Math.max(1L, Math.round(0.05 * sampleRate));
        long minSpan = Math.round(0.5 * sampleRate);
        if (isStart) {
            long base = loopA >= 0 ? loopA : currentPosition();
            long maxA = loopB >= 0 ? Math.max(0L, loopB - minSpan) : durationFrames;
            loopA = Math.max(0L, Math.min(maxA, base + direction * stepFrames));
        } else {
            long base = loopB >= 0 ? loopB : currentPosition();
            long minB = loopA >= 0 ? Math.min(durationFrames, loopA + minSpan) : 0L;
            loopB = Math.max(minB, Math.min(durationFrames, base + direction * stepFrames));
        }
        if (loopEnabled && hasValidBounds()) {
            listener.onApplyLoop(loopA, loopB, leadSec, gapSec, rounds);
        } else {
            listener.onMarkersUpdated(loopA, loopB, false);
        }
        syncBoundsUi();
    }

    private boolean hasValidBounds() {
        long minSpan = Math.round(0.5 * sampleRate);
        return loopA >= 0 && loopB > loopA && loopB <= durationFrames && (loopB - loopA) >= minSpan;
    }

    private void syncBoundsUi() {
        aTimeView.setText(loopA >= 0 ? UiUtil.formatTimeExact(loopA, sampleRate) : context.getString(R.string.loop_not_set));
        bTimeView.setText(loopB >= 0 ? UiUtil.formatTimeExact(loopB, sampleRate) : context.getString(R.string.loop_not_set));
        hintView.setTextColor(palette.inkSecondary);
        if (loopA < 0 && loopB < 0) {
            hintView.setText(R.string.loop_hint_empty);
        } else if (loopA >= 0 && loopB < 0) {
            hintView.setText(R.string.loop_hint_need_b);
        } else if (!hasValidBounds()) {
            hintView.setText(R.string.loop_hint_invalid);
            hintView.setTextColor(palette.danger);
        } else {
            double spanSec = (loopB - loopA) / (double) sampleRate;
            hintView.setText(context.getString(R.string.loop_hint_span, spanSec));
        }
        if (loopEnabled) {
            primaryBtn.setText(R.string.loop_exit_action);
            primaryBtn.setTextColor(palette.danger);
            primaryBtn.setBackground(UiUtil.rippleRounded(context, palette.dangerTint, palette.ripple, 24f));
        } else {
            primaryBtn.setText(R.string.loop_start_action);
            primaryBtn.setTextColor(palette.onPrimary);
            primaryBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 24f));
        }
    }

    private void syncChips() {
        for (int i = 0; i < LEAD_OPTIONS.length; i++) {
            boolean active = Math.abs(LEAD_OPTIONS[i] - leadSec) < 0.05;
            styleSmallChip(leadChips[i], active);
        }
        for (int i = 0; i < GAP_OPTIONS.length; i++) {
            boolean active = Math.abs(GAP_OPTIONS[i] - gapSec) < 0.05;
            styleSmallChip(gapChips[i], active);
        }
        for (int i = 0; i < ROUND_OPTIONS.length; i++) {
            boolean active = ROUND_OPTIONS[i] == rounds;
            styleSmallChip(roundChips[i], active);
        }
        roundValueView.setText(rounds == 0 ? context.getString(R.string.loop_rounds_infinite) : context.getString(R.string.loop_round_chip, rounds));
    }

    private void notifyPrepOrReapply() {
        if (loopEnabled && hasValidBounds()) {
            listener.onApplyLoop(loopA, loopB, leadSec, gapSec, rounds);
        } else {
            listener.onPrepChanged(leadSec, gapSec, rounds);
        }
    }

    private TextView sectionLabel(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTextColor(palette.inkSecondary);
        tv.setPadding(0, 0, 0, UiUtil.dp(context, 6));
        return tv;
    }

    private TextView actionPill(String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(palette.ink);
        tv.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 16f));
        UiUtil.attachSpringPress(tv);
        return tv;
    }

    private TextView smallChip(String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        styleSmallChip(tv, false);
        return tv;
    }

    private void styleSmallChip(TextView chip, boolean selected) {
        chip.setTextColor(selected ? palette.onPrimary : palette.ink);
        chip.setBackground(UiUtil.rippleRounded(
                context, selected ? palette.primary : palette.surface, palette.ripple, 12f));
    }
}

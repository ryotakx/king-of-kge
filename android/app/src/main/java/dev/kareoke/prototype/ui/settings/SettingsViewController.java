package dev.kareoke.prototype.ui.settings;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.android.material.materialswitch.MaterialSwitch;
import dev.kareoke.prototype.AccompanimentJobs;
import dev.kareoke.prototype.AppTheme;
import dev.kareoke.prototype.BuildConfig;
import dev.kareoke.prototype.LibraryRepository;
import dev.kareoke.prototype.LocaleUtil;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.SegmentedPillView;
import dev.kareoke.prototype.ui.widgets.StorageBarView;

/**
 * FlClash-inspired grouped card Settings tab: appearance (6 themes),
 * accompaniment jobs, device transfer, visual storage breakdown, and language.
 */
public final class SettingsViewController {
    public interface Listener {
        void onLanguageSelected(boolean english);
        void onThemeSelected(AppTheme theme);
        void onNightModeSelected(ThemePalette.NightMode mode);
        void onAutoAccompanimentChanged(boolean enabled);
        void onDevicePairing();
        void onCheckUpdates();
    }

    private final Context context;
    private final Listener listener;
    private final ScrollView scroll;
    private final LinearLayout container;
    private final TextView pageTitle;

    // Appearance card
    private final LinearLayout appearanceCard;
    private final TextView appearanceHeading;
    private final TextView nightLabel;
    private final SegmentedPillView nightSegmented;
    private final TextView themeLabel;
    private final FrameLayout[] swatchRings = new FrameLayout[AppTheme.values().length];
    private final ImageView[] swatchChecks = new ImageView[AppTheme.values().length];
    private final View[] swatchButtons = new View[AppTheme.values().length];

    // Accompaniment card
    private final LinearLayout accompCard;
    private final TextView accompHeading;
    private final TextView autoGenLabel;
    private final MaterialSwitch autoGenSwitch;
    private final TextView accompTotal;
    private final TextView accompDetail;
    private final ProgressBar accompBar;

    // Device pairing card
    private final LinearLayout pairingCard;
    private final TextView pairingLabel;
    private final TextView pairingSub;

    // Storage card
    private final LinearLayout storageCard;
    private final TextView storageHeading;
    private final TextView storageCountBadge;
    private final TextView storageTotalValue;
    private final StorageBarView storageBar;
    private final View dotTracks;
    private final View dotAccomp;
    private final View dotCache;
    private final TextView labelTracks;
    private final TextView labelAccomp;
    private final TextView labelCache;
    private final TextView valueTracks;
    private final TextView valueAccomp;
    private final TextView valueCache;

    // Language card (bottom), update card & minimal version footer
    private final LinearLayout languageCard;
    private final TextView languageHeading;
    private final SegmentedPillView languageSegmented;
    private final LinearLayout updateCard;
    private final TextView updateLabel;
    private final TextView updateSub;
    private final TextView versionView;

    private ThemePalette palette;
    private AppTheme selectedTheme;
    private ThemePalette.NightMode selectedNightMode;
    private LibraryRepository.StorageSummary lastSummary;

    public SettingsViewController(Context context, AppTheme initialTheme,
                                  ThemePalette.NightMode initialNightMode, Listener listener) {
        this.context = context;
        this.selectedTheme = initialTheme;
        this.selectedNightMode = initialNightMode;
        this.listener = listener;

        scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(UiUtil.dp(context, 18), UiUtil.dp(context, 12),
                UiUtil.dp(context, 18), UiUtil.dp(context, 168));

        pageTitle = new TextView(context);
        pageTitle.setText(R.string.settings);
        pageTitle.setTextSize(28);
        pageTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        pageTitle.setPadding(UiUtil.dp(context, 4), 0, 0, UiUtil.dp(context, 14));
        container.addView(pageTitle);

        // 1. Appearance card
        appearanceCard = createCard();
        appearanceHeading = cardHeading(R.string.settings_appearance);
        appearanceCard.addView(appearanceHeading);

        nightLabel = subLabel(R.string.settings_night_mode);
        appearanceCard.addView(nightLabel);

        nightSegmented = new SegmentedPillView(context);
        nightSegmented.setItems(
                context.getString(R.string.night_mode_system),
                context.getString(R.string.night_mode_light),
                context.getString(R.string.night_mode_dark));
        nightSegmented.setSelectedIndex(initialNightMode.ordinal(), false);
        nightSegmented.setOnSelectListener(idx -> {
            ThemePalette.NightMode mode = ThemePalette.NightMode.values()[idx];
            this.selectedNightMode = mode;
            listener.onNightModeSelected(mode);
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 40));
        segLp.bottomMargin = UiUtil.dp(context, 16);
        appearanceCard.addView(nightSegmented, segLp);

        themeLabel = subLabel(R.string.settings_theme_color);
        appearanceCard.addView(themeLabel);

        AppTheme[] themes = AppTheme.values();
        int cols = 6;
        for (int rowStart = 0; rowStart < themes.length; rowStart += cols) {
            LinearLayout swatchesRow = new LinearLayout(context);
            swatchesRow.setOrientation(LinearLayout.HORIZONTAL);
            if (rowStart > 0) {
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                rLp.topMargin = UiUtil.dp(context, 10);
                appearanceCard.addView(swatchesRow, rLp);
            } else {
                appearanceCard.addView(swatchesRow);
            }
            for (int c = 0; c < cols; c++) {
                int idx = rowStart + c;
                if (idx >= themes.length) {
                    swatchesRow.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));
                    continue;
                }
                AppTheme theme = themes[idx];
                LinearLayout col = new LinearLayout(context);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setGravity(Gravity.CENTER);
                col.setPadding(0, UiUtil.dp(context, 4), 0, UiUtil.dp(context, 2));

                FrameLayout ring = new FrameLayout(context);
                int ringSize = UiUtil.dp(context, 46);
                View circle = new View(context);
                circle.setBackground(UiUtil.rounded(context, context.getColor(theme.accent), 19f));
                FrameLayout.LayoutParams circleLp = new FrameLayout.LayoutParams(
                        UiUtil.dp(context, 36), UiUtil.dp(context, 36), Gravity.CENTER);
                ring.addView(circle, circleLp);

                ImageView check = new ImageView(context);
                check.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                UiUtil.tintIcon(check, R.drawable.ic_check, android.graphics.Color.WHITE);
                FrameLayout.LayoutParams checkLp = new FrameLayout.LayoutParams(
                        UiUtil.dp(context, 18), UiUtil.dp(context, 18), Gravity.CENTER);
                ring.addView(check, checkLp);

                swatchRings[idx] = ring;
                swatchChecks[idx] = check;
                col.addView(ring, new LinearLayout.LayoutParams(ringSize, ringSize));

                swatchButtons[idx] = col;

                col.setOnClickListener(v -> {
                    UiUtil.hapticTick(v);
                    this.selectedTheme = theme;
                    updateThemeSwatches();
                    listener.onThemeSelected(theme);
                });
                UiUtil.attachSpringPress(col);
                swatchesRow.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
            }
        }
        container.addView(appearanceCard, cardLayoutParams());

        // 2. Accompaniment generation card
        accompCard = createCard();
        accompHeading = cardHeading(R.string.settings_accompaniment);
        accompCard.addView(accompHeading);

        LinearLayout switchRow = new LinearLayout(context);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        switchRow.setPadding(0, 0, 0, UiUtil.dp(context, 10));

        autoGenLabel = new TextView(context);
        autoGenLabel.setText(R.string.settings_auto_accompaniment);
        autoGenLabel.setTextSize(15.5f);
        switchRow.addView(autoGenLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        autoGenSwitch = new MaterialSwitch(context);
        autoGenSwitch.setChecked(AccompanimentJobs.autoEnabled(context));
        autoGenSwitch.setContentDescription(context.getString(R.string.settings_auto_accompaniment));
        autoGenSwitch.setOnCheckedChangeListener((button, enabled) -> {
            UiUtil.hapticTick(button);
            AccompanimentJobs.setAutoEnabled(context, enabled);
            listener.onAutoAccompanimentChanged(enabled);
        });
        switchRow.addView(autoGenSwitch);
        accompCard.addView(switchRow);

        accompTotal = new TextView(context);
        accompTotal.setText(R.string.accompaniment_loading);
        accompTotal.setTextSize(16);
        accompTotal.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        accompCard.addView(accompTotal);

        accompDetail = new TextView(context);
        accompDetail.setTextSize(13.5f);
        accompDetail.setPadding(0, UiUtil.dp(context, 4), 0, 0);
        accompDetail.setVisibility(View.GONE);
        accompCard.addView(accompDetail);

        accompBar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        accompBar.setMax(100);
        accompBar.setIndeterminate(false);
        accompBar.setVisibility(View.GONE);
        accompBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 8));
        barLp.topMargin = UiUtil.dp(context, 10);
        accompCard.addView(accompBar, barLp);
        container.addView(accompCard, cardLayoutParams());

        // 3. Device pairing card
        pairingCard = createCard();
        pairingLabel = new TextView(context);
        pairingLabel.setText(R.string.device_pairing_title);
        pairingLabel.setTextSize(17);
        pairingLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        pairingCard.addView(pairingLabel);

        pairingSub = new TextView(context);
        pairingSub.setText(R.string.device_pairing_card_sub_idle);
        pairingSub.setTextSize(13);
        pairingSub.setPadding(0, UiUtil.dp(context, 4), 0, 0);
        pairingCard.addView(pairingSub);
        pairingCard.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onDevicePairing();
        });
        UiUtil.attachSpringPress(pairingCard);
        pairingCard.setFocusable(true);
        container.addView(pairingCard, cardLayoutParams());

        // 4. Visual storage breakdown card (3 segments: Original, Backing, Cache)
        storageCard = createCard();
        LinearLayout storageHeader = new LinearLayout(context);
        storageHeader.setOrientation(LinearLayout.HORIZONTAL);
        storageHeader.setGravity(Gravity.CENTER_VERTICAL);
        storageHeader.setPadding(0, 0, 0, UiUtil.dp(context, 10));

        storageHeading = new TextView(context);
        storageHeading.setText(R.string.settings_storage);
        storageHeading.setTextSize(17);
        storageHeading.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        storageHeader.addView(storageHeading, new LinearLayout.LayoutParams(0, -2, 1f));

        storageCountBadge = new TextView(context);
        storageCountBadge.setText("—");
        storageCountBadge.setTextSize(12);
        storageCountBadge.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        storageCountBadge.setPadding(UiUtil.dp(context, 10), UiUtil.dp(context, 4),
                UiUtil.dp(context, 10), UiUtil.dp(context, 4));
        storageHeader.addView(storageCountBadge);
        storageCard.addView(storageHeader);

        storageTotalValue = new TextView(context);
        storageTotalValue.setText("—");
        storageTotalValue.setTextSize(24);
        storageTotalValue.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        storageTotalValue.setFontFeatureSettings("tnum");
        storageTotalValue.setPadding(0, 0, 0, UiUtil.dp(context, 10));
        storageCard.addView(storageTotalValue);

        storageBar = new StorageBarView(context);
        LinearLayout.LayoutParams sBarLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 10));
        sBarLp.bottomMargin = UiUtil.dp(context, 14);
        storageCard.addView(storageBar, sBarLp);

        LinearLayout breakdownRow = new LinearLayout(context);
        breakdownRow.setOrientation(LinearLayout.HORIZONTAL);

        dotTracks = new View(context);
        labelTracks = new TextView(context);
        valueTracks = new TextView(context);
        breakdownRow.addView(buildLegendItem(dotTracks, labelTracks, valueTracks, context.getString(R.string.storage_tracks)),
                new LinearLayout.LayoutParams(0, -2, 1f));

        dotAccomp = new View(context);
        labelAccomp = new TextView(context);
        valueAccomp = new TextView(context);
        breakdownRow.addView(buildLegendItem(dotAccomp, labelAccomp, valueAccomp, context.getString(R.string.storage_accompaniment)),
                new LinearLayout.LayoutParams(0, -2, 1f));

        dotCache = new View(context);
        labelCache = new TextView(context);
        valueCache = new TextView(context);
        breakdownRow.addView(buildLegendItem(dotCache, labelCache, valueCache, context.getString(R.string.storage_cache)),
                new LinearLayout.LayoutParams(0, -2, 1f));

        storageCard.addView(breakdownRow);
        container.addView(storageCard, cardLayoutParams());

        // 5. Language card (placed unobtrusively at the bottom)
        languageCard = createCard();
        languageHeading = cardHeading(R.string.settings_language);
        languageCard.addView(languageHeading);
        languageSegmented = new SegmentedPillView(context);
        languageSegmented.setItems("中文", "English");
        languageSegmented.setSelectedIndex(LocaleUtil.isEnglish(context) ? 1 : 0, false);
        languageSegmented.setOnSelectListener(idx -> listener.onLanguageSelected(idx == 1));
        languageCard.addView(languageSegmented, new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 40)));
        container.addView(languageCard, cardLayoutParams());

        // 6. Manual software update card
        updateCard = createCard();
        updateLabel = new TextView(context);
        updateLabel.setText(R.string.settings_update);
        updateLabel.setTextSize(17);
        updateLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        updateCard.addView(updateLabel);

        updateSub = new TextView(context);
        updateSub.setText(context.getString(R.string.settings_update_sub, BuildConfig.VERSION_NAME));
        updateSub.setTextSize(13);
        updateSub.setPadding(0, UiUtil.dp(context, 4), 0, 0);
        updateCard.addView(updateSub);
        updateCard.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            listener.onCheckUpdates();
        });
        UiUtil.attachSpringPress(updateCard);
        updateCard.setFocusable(true);
        container.addView(updateCard, cardLayoutParams());

        versionView = new TextView(context);
        versionView.setText(context.getString(R.string.app_version_label,
                context.getString(R.string.app_display_name), BuildConfig.VERSION_NAME));
        versionView.setTextSize(12);
        versionView.setGravity(Gravity.CENTER);
        versionView.setPadding(0, UiUtil.dp(context, 2), 0, UiUtil.dp(context, 8));
        container.addView(versionView);

        scroll.addView(container);
    }

    private LinearLayout buildLegendItem(View dot, TextView label, TextView value, String title) {
        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 8), UiUtil.dp(context, 8));
        dotLp.setMarginEnd(UiUtil.dp(context, 6));
        top.addView(dot, dotLp);

        label.setText(title);
        label.setTextSize(12);
        top.addView(label);
        col.addView(top);

        value.setText("—");
        value.setTextSize(14);
        value.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        value.setFontFeatureSettings("tnum");
        value.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 2), 0, 0);
        col.addView(value);
        return col;
    }

    public View getView() {
        return scroll;
    }

    public void setBottomPadding(int bottomPx) {
        container.setPadding(UiUtil.dp(context, 18), UiUtil.dp(context, 12),
                UiUtil.dp(context, 18), bottomPx);
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        pageTitle.setTextColor(palette.ink);

        styleCard(appearanceCard);
        appearanceHeading.setTextColor(palette.ink);
        nightLabel.setTextColor(palette.inkSecondary);
        nightSegmented.applyTheme(palette);
        themeLabel.setTextColor(palette.inkSecondary);
        updateThemeSwatches();

        styleCard(accompCard);
        accompHeading.setTextColor(palette.ink);
        autoGenLabel.setTextColor(palette.ink);
        autoGenSwitch.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{palette.onPrimary, palette.inkMuted}));
        autoGenSwitch.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{palette.primary, palette.surfaceVariant}));
        accompTotal.setTextColor(palette.ink);
        accompDetail.setTextColor(palette.inkSecondary);
        accompBar.setProgressTintList(ColorStateList.valueOf(palette.primary));
        accompBar.setProgressBackgroundTintList(ColorStateList.valueOf(palette.surfaceVariant));

        pairingCard.setBackground(UiUtil.rippleStroke(
                context, palette.surface, palette.outlineSubtle, 1f, palette.ripple, 22f));
        pairingLabel.setTextColor(palette.ink);
        pairingSub.setTextColor(palette.inkSecondary);

        styleCard(storageCard);
        storageHeading.setTextColor(palette.ink);
        storageCountBadge.setTextColor(palette.primary);
        storageCountBadge.setBackground(UiUtil.rounded(context, palette.surfaceAccentTint, 12f));
        storageTotalValue.setTextColor(palette.ink);

        int cTracks = palette.primary;
        int cAccomp = palette.withAlpha(palette.primary, 130);
        int cCache = palette.inkMuted;
        dotTracks.setBackground(UiUtil.rounded(context, cTracks, 4f));
        dotAccomp.setBackground(UiUtil.rounded(context, cAccomp, 4f));
        dotCache.setBackground(UiUtil.rounded(context, cCache, 4f));
        labelTracks.setTextColor(palette.inkSecondary);
        labelAccomp.setTextColor(palette.inkSecondary);
        labelCache.setTextColor(palette.inkSecondary);
        valueTracks.setTextColor(palette.ink);
        valueAccomp.setTextColor(palette.ink);
        valueCache.setTextColor(palette.ink);
        refreshStorageBar();

        styleCard(languageCard);
        languageHeading.setTextColor(palette.ink);
        languageSegmented.applyTheme(palette);

        updateCard.setBackground(UiUtil.rippleStroke(
                context, palette.surface, palette.outlineSubtle, 1f, palette.ripple, 22f));
        updateLabel.setTextColor(palette.ink);
        updateSub.setTextColor(palette.inkSecondary);

        versionView.setTextColor(palette.inkMuted);
    }

    public void showAccompanimentOverview(LibraryRepository.AccompanimentOverview overview) {
        String total = context.getString(R.string.accompaniment_total, overview.completed, overview.total);
        if (!TextUtils.equals(accompTotal.getText(), total)) accompTotal.setText(total);

        boolean active = overview.activeTitle != null;
        if (!AccompanimentJobs.autoEnabled(context)) {
            accompDetail.setVisibility(View.GONE);
            accompBar.setVisibility(View.GONE);
            return;
        }
        String detail;
        if (active) {
            detail = context.getString(R.string.accompaniment_active, overview.activeTitle, overview.percent);
            if (accompBar.getProgress() != overview.percent) {
                accompBar.setProgress(overview.percent, true);
            }
        } else if (overview.total == 0) {
            detail = context.getString(R.string.accompaniment_empty);
        } else if (overview.completed == overview.total) {
            detail = context.getString(R.string.accompaniment_complete);
        } else {
            int msg = overview.scheduled ? R.string.accompaniment_waiting : R.string.accompaniment_incomplete;
            detail = context.getString(msg, overview.total - overview.completed);
        }
        if (!TextUtils.equals(accompDetail.getText(), detail)) accompDetail.setText(detail);
        accompDetail.setVisibility(View.VISIBLE);
        accompBar.setVisibility(active ? View.VISIBLE : View.GONE);
    }

    public void showAccompanimentUnavailable() {
        accompTotal.setText(R.string.accompaniment_unavailable);
        accompDetail.setVisibility(View.GONE);
        accompBar.setVisibility(View.GONE);
    }

    public void showStorageSummary(LibraryRepository.StorageSummary summary) {
        this.lastSummary = summary;
        storageCountBadge.setText(context.getString(R.string.storage_count_badge, summary.trackCount));
        storageTotalValue.setText(UiUtil.formatBytes(summary.totalBytes()));
        valueTracks.setText(UiUtil.formatBytes(summary.tracksBytes));
        valueAccomp.setText(UiUtil.formatBytes(summary.accompanimentsBytes));
        valueCache.setText(UiUtil.formatBytes(summary.cacheBytes));
        refreshStorageBar();
    }

    private void refreshStorageBar() {
        if (palette == null) return;
        int cTracks = palette.primary;
        int cAccomp = palette.withAlpha(palette.primary, 130);
        int cCache = palette.inkMuted;
        long[] segs = lastSummary == null
                ? new long[]{0L, 0L, 0L}
                : new long[]{lastSummary.tracksBytes, lastSummary.accompanimentsBytes, lastSummary.cacheBytes};
        storageBar.setData(segs, new int[]{cTracks, cAccomp, cCache}, palette.surfaceVariant);
    }

    private void updateThemeSwatches() {
        if (palette == null) return;
        AppTheme[] themes = AppTheme.values();
        for (int i = 0; i < themes.length; i++) {
            boolean selected = themes[i] == selectedTheme;
            swatchButtons[i].setContentDescription(context.getString(selected
                    ? R.string.theme_swatch_selected_description : R.string.theme_swatch_description, i + 1));
            if (selected) {
                GradientDrawable ring = UiUtil.roundedStroke(
                        context, 0x00000000, palette.primary, 2.5f, 23f);
                swatchRings[i].setBackground(ring);
                swatchChecks[i].setVisibility(View.VISIBLE);
            } else {
                swatchRings[i].setBackground(null);
                swatchChecks[i].setVisibility(View.GONE);
            }
        }
    }

    private LinearLayout createCard() {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(UiUtil.dp(context, 18), UiUtil.dp(context, 16),
                UiUtil.dp(context, 18), UiUtil.dp(context, 16));
        return card;
    }

    private void styleCard(LinearLayout card) {
        card.setBackground(UiUtil.roundedStroke(
                context, palette.surface, palette.outlineSubtle, 1f, 22f));
    }

    private LinearLayout.LayoutParams cardLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = UiUtil.dp(context, 14);
        return lp;
    }

    private TextView cardHeading(int resId) {
        TextView tv = new TextView(context);
        tv.setText(resId);
        tv.setTextSize(17);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setPadding(0, 0, 0, UiUtil.dp(context, 12));
        return tv;
    }

    private TextView subLabel(int resId) {
        TextView tv = new TextView(context);
        tv.setText(resId);
        tv.setTextSize(13);
        tv.setPadding(0, 0, 0, UiUtil.dp(context, 8));
        return tv;
    }
}

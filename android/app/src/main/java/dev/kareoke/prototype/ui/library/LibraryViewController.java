package dev.kareoke.prototype.ui.library;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Space;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import dev.kareoke.prototype.LibraryRepository;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.TrackEntity;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.sheets.ActionSheetHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Library tab view controller with expandable search, filter pills, empty state, and card list.
 */
public final class LibraryViewController {
    public interface Listener {
        void onTrackSelected(TrackEntity track);
        void onTrackMore(TrackEntity track);
        void onImportRequested();
        void onImportMacRequested();
        void onImportPhoneRequested();
    }

    private final Context context;
    private final Listener listener;
    private final LinearLayout root;
    private final TextView titleView;
    private final TextView countView;
    private final ImageView searchBtn;
    private final ImageView addBtn;
    private final LinearLayout searchRow;
    private final EditText searchInput;
    private final ImageView searchClearBtn;
    private static final String PREFS_NAME = "kareoke_library_prefs";
    private static final String KEY_SORT_FIELD = "sort_field";
    private static final String KEY_SORT_DIR = "sort_direction";

    private final TextView chipAll;
    private final TextView chipAccomp;
    private final LinearLayout sortPill;
    private final ImageView sortIcon;
    private final TextView sortLabel;
    private final RecyclerView recyclerView;
    private final LibraryTrackAdapter adapter;
    private final LinearLayout emptyBox;
    private final ImageView emptyIcon;
    private final TextView emptyTitle;
    private final TextView emptyDesc;
    private final LinearLayout emptyActions;
    private final Button emptyComputerBtn;
    private final Button emptyPhoneBtn;

    private ThemePalette palette;
    private List<LibraryRepository.TrackListItem> allItems = new ArrayList<>();
    private LibraryFilter.FilterChip activeChip = LibraryFilter.FilterChip.ALL;
    private LibraryFilter.SortField sortField;
    private LibraryFilter.SortDirection sortDirection;
    private String query = "";
    private String currentTrackId;
    private boolean playing;
    private boolean searchVisible = false;

    public LibraryViewController(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.sortField = LibraryFilter.SortField.fromKey(prefs.getString(KEY_SORT_FIELD, null));
        this.sortDirection = LibraryFilter.SortDirection.fromKey(prefs.getString(KEY_SORT_DIR, null));

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiUtil.dp(context, 18), UiUtil.dp(context, 12),
                UiUtil.dp(context, 18), 0);

        // Top header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiUtil.dp(context, 4), 0, 0, UiUtil.dp(context, 4));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(context);
        titleView.setText(R.string.app_display_name);
        titleView.setTextSize(28);
        titleView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titleCol.addView(titleView);

        countView = new TextView(context);
        countView.setText(R.string.library_subtitle_offline);
        countView.setTextSize(13);
        titleCol.addView(countView);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        searchBtn = createHeaderIconButton(R.drawable.ic_search, context.getString(R.string.library_search_desc));
        searchBtn.setOnClickListener(v -> toggleSearch());
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 44), UiUtil.dp(context, 44));
        searchLp.setMarginEnd(UiUtil.dp(context, 8));
        header.addView(searchBtn, searchLp);

        addBtn = createHeaderIconButton(R.drawable.ic_add, context.getString(R.string.library_import_desc));
        addBtn.setOnClickListener(v -> listener.onImportRequested());
        header.addView(addBtn, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 44), UiUtil.dp(context, 44)));
        root.addView(header);

        // Expandable search bar
        searchRow = new LinearLayout(context);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(UiUtil.dp(context, 14), 0, UiUtil.dp(context, 8), 0);
        searchRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams searchRowLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 44));
        searchRowLp.topMargin = UiUtil.dp(context, 10);

        searchInput = new EditText(context);
        searchInput.setBackground(null);
        searchInput.setSingleLine(true);
        searchInput.setHint(R.string.library_search_hint);
        searchInput.setTextSize(15);
        searchInput.setPadding(0, 0, 0, 0);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                query = s == null ? "" : s.toString();
                searchClearBtn.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilterAndRender();
            }
        });
        searchRow.addView(searchInput, new LinearLayout.LayoutParams(0, -2, 1f));

        searchClearBtn = new ImageView(context);
        searchClearBtn.setScaleType(ImageView.ScaleType.CENTER);
        searchClearBtn.setVisibility(View.GONE);
        searchClearBtn.setContentDescription(context.getString(R.string.library_search_clear_desc));
        searchClearBtn.setOnClickListener(v -> searchInput.setText(""));
        searchRow.addView(searchClearBtn, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 36), UiUtil.dp(context, 36)));
        root.addView(searchRow, searchRowLp);

        // Filter chips row
        LinearLayout chipsRow = new LinearLayout(context);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(-1, -2);
        chipsLp.topMargin = UiUtil.dp(context, 10);
        chipsLp.bottomMargin = UiUtil.dp(context, 10);

        chipAll = createFilterChip(context.getString(R.string.filter_all), LibraryFilter.FilterChip.ALL);
        chipAccomp = createFilterChip(context.getString(R.string.filter_accompaniment), LibraryFilter.FilterChip.ACCOMPANIMENT);
        chipsRow.addView(chipAll, chipLayoutParams());
        chipsRow.addView(chipAccomp, chipLayoutParams());
        chipsRow.addView(new Space(context), new LinearLayout.LayoutParams(0, 1, 1f));

        sortPill = new LinearLayout(context);
        sortPill.setOrientation(LinearLayout.HORIZONTAL);
        sortPill.setGravity(Gravity.CENTER_VERTICAL);
        sortPill.setPadding(UiUtil.dp(context, 12), UiUtil.dp(context, 7),
                UiUtil.dp(context, 12), UiUtil.dp(context, 7));

        sortIcon = new ImageView(context);
        sortIcon.setImageResource(R.drawable.ic_sort);
        sortIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams sortIconLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 15), UiUtil.dp(context, 15));
        sortIconLp.setMarginEnd(UiUtil.dp(context, 5));
        sortPill.addView(sortIcon, sortIconLp);

        sortLabel = new TextView(context);
        sortLabel.setTextSize(12.5f);
        sortLabel.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        sortLabel.setSingleLine(true);
        sortPill.addView(sortLabel);
        updateSortLabel();

        sortPill.setOnClickListener(v -> {
            if (palette == null) return;
            UiUtil.hapticTick(v);
            ActionSheetHelper.showSortSheet(context, palette, sortField, sortDirection, (field, dir) -> {
                sortField = field;
                sortDirection = dir;
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putString(KEY_SORT_FIELD, field.key)
                        .putString(KEY_SORT_DIR, dir.key)
                        .apply();
                updateSortLabel();
                styleChips();
                applyFilterAndRender();
            });
        });
        UiUtil.attachSpringPress(sortPill);
        chipsRow.addView(sortPill, new LinearLayout.LayoutParams(-2, -2));
        root.addView(chipsRow, chipsLp);

        // Content container (RecyclerView + Empty state)
        FrameLayout listHost = new FrameLayout(context);
        adapter = new LibraryTrackAdapter(new LibraryTrackAdapter.Listener() {
            @Override public void onTrackClick(TrackEntity track) { listener.onTrackSelected(track); }
            @Override public void onTrackMore(TrackEntity track) { listener.onTrackMore(track); }
        });
        recyclerView = new RecyclerView(context);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setAdapter(adapter);
        recyclerView.setClipToPadding(false);
        recyclerView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        recyclerView.setPadding(0, UiUtil.dp(context, 2), 0, UiUtil.dp(context, 168));
        listHost.addView(recyclerView, new FrameLayout.LayoutParams(-1, -1));

        emptyBox = new LinearLayout(context);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.setPadding(UiUtil.dp(context, 24), UiUtil.dp(context, 48),
                UiUtil.dp(context, 24), UiUtil.dp(context, 140));
        emptyBox.setVisibility(View.GONE);

        emptyIcon = new ImageView(context);
        emptyIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        emptyBox.addView(emptyIcon, new LinearLayout.LayoutParams(
                UiUtil.dp(context, 48), UiUtil.dp(context, 48)));

        emptyTitle = new TextView(context);
        emptyTitle.setText(R.string.library_empty_title);
        emptyTitle.setTextSize(18);
        emptyTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        emptyTitle.setGravity(Gravity.CENTER);
        emptyTitle.setPadding(0, UiUtil.dp(context, 14), 0, UiUtil.dp(context, 6));
        emptyBox.addView(emptyTitle);

        emptyDesc = new TextView(context);
        emptyDesc.setText(R.string.library_empty_desc);
        emptyDesc.setTextSize(14);
        emptyDesc.setGravity(Gravity.CENTER);
        emptyDesc.setLineSpacing(UiUtil.dpf(context, 3f), 1f);
        emptyBox.addView(emptyDesc);

        emptyActions = new LinearLayout(context);
        emptyActions.setOrientation(LinearLayout.HORIZONTAL);
        emptyActions.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = UiUtil.dp(context, 22);

        emptyComputerBtn = new Button(context);
        emptyComputerBtn.setText(R.string.action_import_mac);
        emptyComputerBtn.setAllCaps(false);
        emptyComputerBtn.setTextSize(14);
        emptyComputerBtn.setStateListAnimator(null);
        emptyComputerBtn.setMinHeight(UiUtil.dp(context, 46));
        emptyComputerBtn.setOnClickListener(v -> listener.onImportMacRequested());
        UiUtil.attachSpringPress(emptyComputerBtn);
        LinearLayout.LayoutParams btn1Lp = new LinearLayout.LayoutParams(0, -2, 1f);
        btn1Lp.setMarginEnd(UiUtil.dp(context, 8));
        emptyActions.addView(emptyComputerBtn, btn1Lp);

        emptyPhoneBtn = new Button(context);
        emptyPhoneBtn.setText(R.string.action_import_phone);
        emptyPhoneBtn.setAllCaps(false);
        emptyPhoneBtn.setTextSize(14);
        emptyPhoneBtn.setStateListAnimator(null);
        emptyPhoneBtn.setMinHeight(UiUtil.dp(context, 46));
        emptyPhoneBtn.setOnClickListener(v -> listener.onImportPhoneRequested());
        UiUtil.attachSpringPress(emptyPhoneBtn);
        LinearLayout.LayoutParams btn2Lp = new LinearLayout.LayoutParams(0, -2, 1f);
        btn2Lp.setMarginStart(UiUtil.dp(context, 8));
        emptyActions.addView(emptyPhoneBtn, btn2Lp);

        emptyBox.addView(emptyActions, actionsLp);
        listHost.addView(emptyBox, new FrameLayout.LayoutParams(-1, -1));

        root.addView(listHost, new LinearLayout.LayoutParams(-1, 0, 1f));
    }

    public View getView() {
        return root;
    }

    public void setListBottomPadding(int bottomPx) {
        recyclerView.setPadding(0, UiUtil.dp(context, 2), 0, bottomPx);
    }

    public void applyTheme(ThemePalette palette) {
        this.palette = palette;
        titleView.setTextColor(palette.ink);
        countView.setTextColor(palette.inkMuted);

        UiUtil.tintIcon(searchBtn, searchVisible ? R.drawable.ic_close : R.drawable.ic_search, palette.ink);
        searchBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 22f));

        UiUtil.tintIcon(addBtn, R.drawable.ic_add, palette.onPrimary);
        addBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 22f));

        searchRow.setBackground(UiUtil.roundedStroke(context, palette.surface, palette.outlineSubtle, 1f, 16f));
        searchInput.setTextColor(palette.ink);
        searchInput.setHintTextColor(palette.inkMuted);
        UiUtil.tintIcon(searchClearBtn, R.drawable.ic_close, palette.inkMuted);

        styleChips();

        UiUtil.tintIcon(emptyIcon, R.drawable.ic_music_note, palette.primary);
        emptyTitle.setTextColor(palette.ink);
        emptyDesc.setTextColor(palette.inkSecondary);
        emptyComputerBtn.setTextColor(palette.onPrimary);
        emptyComputerBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 23f));
        emptyPhoneBtn.setTextColor(palette.ink);
        emptyPhoneBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 23f));

        adapter.updateThemeAndPlayback(currentTrackId, playing, palette);
    }

    public void setTracks(List<LibraryRepository.TrackListItem> items,
                          String currentTrackId, boolean playing) {
        this.allItems = items == null ? new ArrayList<>() : items;
        this.currentTrackId = currentTrackId;
        this.playing = playing;
        applyFilterAndRender();
    }

    public void setPlaybackActive(String currentTrackId, boolean playing) {
        if (java.util.Objects.equals(this.currentTrackId, currentTrackId) && this.playing == playing) return;
        this.currentTrackId = currentTrackId;
        this.playing = playing;
        adapter.updateThemeAndPlayback(currentTrackId, playing, palette);
    }

    public List<LibraryRepository.TrackListItem> orderedTracks() {
        return LibraryFilter.sort(
                LibraryFilter.filter(allItems, query, activeChip),
                sortField,
                sortDirection);
    }

    public boolean canSkipTracks() {
        return orderedTracks().size() > 1;
    }

    public TrackEntity findAdjacentTrack(String trackId, int delta) {
        List<LibraryRepository.TrackListItem> ordered = orderedTracks();
        if (ordered.size() <= 1) return null;
        int idx = -1;
        if (trackId != null) {
            for (int i = 0; i < ordered.size(); i++) {
                if (trackId.equals(ordered.get(i).track.id)) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx < 0) {
            return delta >= 0 ? ordered.get(0).track : ordered.get(ordered.size() - 1).track;
        }
        int nextIdx = ((idx + delta) % ordered.size() + ordered.size()) % ordered.size();
        return ordered.get(nextIdx).track;
    }

    public void updateLiveAccompaniment(String activeTrackId, int percent, java.util.Set<String> failedIds) {
        if (allItems.isEmpty()) return;
        boolean changed = false;
        List<LibraryRepository.TrackListItem> updated = new ArrayList<>(allItems.size());
        for (LibraryRepository.TrackListItem item : allItems) {
            int nextPercent = (activeTrackId != null && activeTrackId.equals(item.track.id)
                    && !item.hasAccompaniment && percent >= 0 && percent < 100) ? percent : -1;
            boolean nextFailed = !item.hasAccompaniment && nextPercent < 0
                    && failedIds != null && failedIds.contains(item.track.id);
            if (item.generatingPercent != nextPercent || item.accompanimentFailed != nextFailed) {
                changed = true;
                updated.add(new LibraryRepository.TrackListItem(
                        item.track, item.hasAccompaniment, item.hasLyrics,
                        item.semitones, item.speed, item.loopEnabled,
                        item.lastPracticedAt, nextPercent, nextFailed));
            } else {
                updated.add(item);
            }
        }
        if (changed) {
            this.allItems = updated;
            applyFilterAndRender();
        }
    }

    private void toggleSearch() {
        searchVisible = !searchVisible;
        searchRow.setVisibility(searchVisible ? View.VISIBLE : View.GONE);
        if (palette != null) {
            UiUtil.tintIcon(searchBtn, searchVisible ? R.drawable.ic_close : R.drawable.ic_search, palette.ink);
        }
        InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (searchVisible) {
            searchInput.requestFocus();
            if (imm != null) imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
        } else {
            searchInput.setText("");
            searchInput.clearFocus();
            if (imm != null) imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    private void applyFilterAndRender() {
        List<LibraryRepository.TrackListItem> filtered = LibraryFilter.sort(
                LibraryFilter.filter(allItems, query, activeChip),
                sortField,
                sortDirection);
        sortPill.setVisibility(allItems.isEmpty() ? View.GONE : View.VISIBLE);
        if (allItems.isEmpty()) {
            countView.setText(R.string.library_subtitle_offline);
            recyclerView.setVisibility(View.GONE);
            emptyBox.setVisibility(View.VISIBLE);
            emptyTitle.setText(R.string.library_empty_title);
            emptyDesc.setText(R.string.library_empty_desc);
            emptyActions.setVisibility(View.VISIBLE);
        } else if (filtered.isEmpty()) {
            countView.setText(context.getString(R.string.library_count_total, allItems.size()));
            recyclerView.setVisibility(View.GONE);
            emptyBox.setVisibility(View.VISIBLE);
            emptyTitle.setText(R.string.library_search_empty);
            emptyDesc.setText(R.string.library_search_empty_desc);
            emptyActions.setVisibility(View.GONE);
        } else {
            String summary = filtered.size() == allItems.size()
                    ? context.getString(R.string.library_count_total, allItems.size())
                    : context.getString(R.string.library_count_filtered, filtered.size(), allItems.size());
            countView.setText(summary);
            recyclerView.setVisibility(View.VISIBLE);
            emptyBox.setVisibility(View.GONE);
            adapter.submit(filtered, currentTrackId, playing, palette);
        }
    }

    private ImageView createHeaderIconButton(int iconRes, String desc) {
        ImageView iv = new ImageView(context);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setContentDescription(desc);
        iv.setImageResource(iconRes);
        UiUtil.attachSpringPress(iv);
        return iv;
    }

    private TextView createFilterChip(String text, LibraryFilter.FilterChip chip) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 7),
                UiUtil.dp(context, 14), UiUtil.dp(context, 7));
        tv.setOnClickListener(v -> {
            if (activeChip != chip) {
                activeChip = chip;
                UiUtil.hapticTick(v);
                styleChips();
                applyFilterAndRender();
            }
        });
        UiUtil.attachSpringPress(tv);
        return tv;
    }

    private LinearLayout.LayoutParams chipLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(UiUtil.dp(context, 8));
        return lp;
    }

    private void styleChips() {
        if (palette == null) return;
        styleSingleChip(chipAll, activeChip == LibraryFilter.FilterChip.ALL);
        styleSingleChip(chipAccomp, activeChip == LibraryFilter.FilterChip.ACCOMPANIMENT);
        boolean customSort = sortField != LibraryFilter.SortField.IMPORTED_AT
                || sortDirection != LibraryFilter.SortDirection.DESC;
        int sortBg = customSort ? palette.surfaceAccentTint : palette.surfaceVariant;
        int sortFg = customSort ? palette.primary : palette.inkSecondary;
        sortPill.setBackground(UiUtil.rippleRounded(context, sortBg, palette.ripple, 18f));
        UiUtil.tintIcon(sortIcon, R.drawable.ic_sort, sortFg);
        sortLabel.setTextColor(sortFg);
    }

    private void updateSortLabel() {
        int fieldRes = switch (sortField) {
            case TITLE -> R.string.sort_by_name;
            case ARTIST -> R.string.sort_by_artist;
            case IMPORTED_AT -> R.string.sort_by_added;
        };
        String fieldText = context.getString(fieldRes);
        String arrow = sortDirection == LibraryFilter.SortDirection.ASC ? "↑" : "↓";
        sortLabel.setText(fieldText + " " + arrow);
        String dirText = context.getString(
                sortDirection == LibraryFilter.SortDirection.ASC ? R.string.sort_asc : R.string.sort_desc);
        sortPill.setContentDescription(context.getString(R.string.sort_button_cd, fieldText, dirText));
    }

    private void styleSingleChip(TextView chip, boolean selected) {
        chip.setTextColor(selected ? palette.onPrimary : palette.inkSecondary);
        chip.setBackground(UiUtil.rippleRounded(
                context,
                selected ? palette.primary : palette.surfaceVariant,
                palette.ripple,
                18f));
    }
}

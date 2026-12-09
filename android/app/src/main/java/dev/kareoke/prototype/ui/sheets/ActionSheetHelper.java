package dev.kareoke.prototype.ui.sheets;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import dev.kareoke.prototype.LibraryRepository;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.TrackEntity;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.library.LibraryFilter;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import dev.kareoke.prototype.ui.widgets.SegmentedPillView;

/**
 * Import menu sheet (prioritizing Mac sync), sort sheet, track action sheet, and themed dialogs.
 */
public final class ActionSheetHelper {
    public interface SortChoiceListener {
        void onSortChanged(LibraryFilter.SortField field, LibraryFilter.SortDirection direction);
    }

    public interface ImportChoiceListener {
        void onMacSyncImport();
        void onPhoneFileImport();
        void onBrowserImport();
    }

    public interface TrackActionListener {
        void onImportLyrics(TrackEntity track);
        default void onManualFetch(TrackEntity track) {}
        void onAdjustLyricsOffset(TrackEntity track);
        default void onDeleteLyrics(TrackEntity track) {}
        default void onImportAccompaniment(TrackEntity track) {}
        default void onGenerateAccompaniment(TrackEntity track) {}
        void onRenameTrack(TrackEntity track);
        void onDeleteTrack(TrackEntity track);
    }

    public interface RenameListener {
        void onConfirm(String title, String artist);
    }

    private ActionSheetHelper() {}

    public static void showImportMenu(Context context, ThemePalette palette,
                                      ImportChoiceListener listener) {
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(context);
        title.setText(R.string.library_import_desc);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        title.setPadding(0, 0, 0, UiUtil.dp(context, 14));
        body.addView(title);

        BottomSheetDialog[] holder = new BottomSheetDialog[1];

        View macRow = buildOptionCard(context, palette, R.drawable.ic_wifi,
                context.getString(R.string.action_import_mac),
                context.getString(R.string.action_import_mac_desc),
                false, true);
        macRow.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            holder[0].dismiss();
            listener.onMacSyncImport();
        });
        body.addView(macRow);

        View phoneRow = buildOptionCard(context, palette, R.drawable.ic_folder,
                context.getString(R.string.action_import_phone),
                context.getString(R.string.action_import_phone_desc),
                false, false);
        phoneRow.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            holder[0].dismiss();
            listener.onPhoneFileImport();
        });
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, -2);
        pLp.topMargin = UiUtil.dp(context, 10);
        body.addView(phoneRow, pLp);

        View browserRow = buildOptionCard(context, palette, R.drawable.ic_computer,
                context.getString(R.string.action_import_computer),
                context.getString(R.string.action_import_computer_desc),
                false, false);
        browserRow.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            holder[0].dismiss();
            listener.onBrowserImport();
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        bLp.topMargin = UiUtil.dp(context, 10);
        body.addView(browserRow, bLp);

        holder[0] = BottomSheetHelper.create(context, palette, body, 0.45f);
        holder[0].show();
    }

    public static void showTrackMenu(Context context, ThemePalette palette,
                                     TrackEntity track, boolean showOffsetOption,
                                     TrackActionListener listener) {
        showTrackMenu(context, palette, track, showOffsetOption,
                false, false, LibraryRepository.TrackManualFetchMode.NONE, listener);
    }

    public static void showTrackMenu(Context context, ThemePalette palette,
                                     TrackEntity track, boolean showOffsetOption,
                                     LibraryRepository.TrackManualFetchMode fetchMode,
                                     TrackActionListener listener) {
        showTrackMenu(context, palette, track, showOffsetOption,
                showOffsetOption, true, fetchMode, listener);
    }

    public static void showTrackMenu(Context context, ThemePalette palette,
                                     TrackEntity track, boolean showOffsetOption,
                                     boolean hasLyrics, boolean hasAccompaniment,
                                     LibraryRepository.TrackManualFetchMode fetchMode,
                                     TrackActionListener listener) {
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(context);
        title.setText(track.title);
        title.setTextSize(18);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        body.addView(title);

        if (track.artist != null && !track.artist.isBlank()) {
            TextView artist = new TextView(context);
            artist.setText(track.artist);
            artist.setTextSize(13);
            artist.setTextColor(palette.inkSecondary);
            artist.setPadding(0, UiUtil.dp(context, 2), 0, 0);
            body.addView(artist);
        }

        View spacer = new View(context);
        body.addView(spacer, new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 14)));

        BottomSheetDialog[] holder = new BottomSheetDialog[1];

        addActionItem(body, context, palette, R.drawable.ic_lyrics,
                context.getString(R.string.track_menu_import_lyrics), false, () -> {
            holder[0].dismiss();
            listener.onImportLyrics(track);
        });
        if (fetchMode == LibraryRepository.TrackManualFetchMode.FETCH_LYRICS) {
            addActionItem(body, context, palette, R.drawable.ic_search,
                    context.getString(R.string.track_menu_fetch_lyrics), false, () -> {
                holder[0].dismiss();
                listener.onManualFetch(track);
            });
        } else if (fetchMode == LibraryRepository.TrackManualFetchMode.FETCH_ROMAJI) {
            addActionItem(body, context, palette, R.drawable.ic_search,
                    context.getString(R.string.track_menu_fetch_romaji), false, () -> {
                holder[0].dismiss();
                listener.onManualFetch(track);
            });
        }
        if (showOffsetOption) {
            addActionItem(body, context, palette, R.drawable.ic_offset,
                    context.getString(R.string.track_menu_lyrics_offset), false, () -> {
                holder[0].dismiss();
                listener.onAdjustLyricsOffset(track);
            });
        }
        if (hasLyrics) {
            addActionItem(body, context, palette, R.drawable.ic_delete,
                    context.getString(R.string.track_menu_delete_lyrics), true, () -> {
                holder[0].dismiss();
                listener.onDeleteLyrics(track);
            });
        }
        addActionItem(body, context, palette, R.drawable.ic_folder,
                context.getString(R.string.track_menu_import_accomp), false, () -> {
            holder[0].dismiss();
            listener.onImportAccompaniment(track);
        });
        if (!hasAccompaniment) {
            addActionItem(body, context, palette, R.drawable.ic_tune,
                    context.getString(R.string.track_menu_generate_accomp), false, () -> {
                holder[0].dismiss();
                listener.onGenerateAccompaniment(track);
            });
        }
        addActionItem(body, context, palette, R.drawable.ic_edit,
                context.getString(R.string.track_menu_rename), false, () -> {
            holder[0].dismiss();
            listener.onRenameTrack(track);
        });
        addActionItem(body, context, palette, R.drawable.ic_delete,
                context.getString(R.string.track_menu_delete), true, () -> {
            holder[0].dismiss();
            listener.onDeleteTrack(track);
        });

        holder[0] = BottomSheetHelper.create(context, palette, body, 0.55f);
        holder[0].show();
    }

    public static void showDeleteLyricsConfirmDialog(Context context, String songLabel,
                                                     Runnable onConfirm) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.delete_lyrics_confirm_title)
                .setMessage(context.getString(R.string.delete_lyrics_confirm_msg, songLabel))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> onConfirm.run())
                .show();
    }

    public static void showRenameDialog(Context context, ThemePalette palette,
                                        TrackEntity track, RenameListener listener) {
        LinearLayout wrapper = new LinearLayout(context);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        int padH = UiUtil.dp(context, 20);
        wrapper.setPadding(padH, UiUtil.dp(context, 8), padH, UiUtil.dp(context, 4));

        EditText titleInput = createDialogField(context, palette, track.title,
                context.getString(R.string.rename_title_hint));
        wrapper.addView(titleInput, new LinearLayout.LayoutParams(-1, -2));

        EditText artistInput = createDialogField(context, palette,
                track.artist == null ? "" : track.artist,
                context.getString(R.string.rename_artist_hint));
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-1, -2);
        aLp.topMargin = UiUtil.dp(context, 10);
        wrapper.addView(artistInput, aLp);

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.rename_dialog_title)
                .setView(wrapper)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> listener.onConfirm(
                        titleInput.getText().toString(),
                        artistInput.getText().toString()))
                .show();
    }

    private static EditText createDialogField(Context context, ThemePalette palette,
                                              String initial, String hint) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setText(initial);
        input.setHint(hint);
        input.setTextColor(palette.ink);
        input.setHintTextColor(palette.inkMuted);
        input.setBackground(UiUtil.roundedStroke(
                context, palette.surfaceVariant, palette.outlineSubtle, 1f, 12f));
        input.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 12),
                UiUtil.dp(context, 14), UiUtil.dp(context, 12));
        return input;
    }

    public static void showDeleteConfirmDialog(Context context, String label, Runnable onConfirm) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.delete_dialog_title)
                .setMessage(context.getString(R.string.delete_dialog_message, label))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> onConfirm.run())
                .show();
    }

    private static void addActionItem(LinearLayout container, Context context, ThemePalette palette,
                                      int iconRes, String title, boolean danger, Runnable action) {
        View row = buildOptionCard(context, palette, iconRes, title, null, danger, false);
        row.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            action.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = UiUtil.dp(context, 8);
        container.addView(row, lp);
    }

    private static View buildOptionCard(Context context, ThemePalette palette, int iconRes,
                                        String titleText, String subText, boolean danger, boolean highlighted) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 13),
                UiUtil.dp(context, 14), UiUtil.dp(context, 13));
        int bgColor = danger ? palette.dangerTint : (highlighted ? palette.surfaceAccentTint : palette.surfaceVariant);
        row.setBackground(UiUtil.rippleRounded(context, bgColor, palette.ripple, 16f));
        UiUtil.attachSpringPress(row);

        ImageView icon = new ImageView(context);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        UiUtil.tintIcon(icon, iconRes, danger ? palette.danger : palette.primary);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 22), UiUtil.dp(context, 22));
        iconLp.setMarginEnd(UiUtil.dp(context, 12));
        row.addView(icon, iconLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText(titleText);
        title.setTextSize(15.5f);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(danger ? palette.danger : (highlighted ? palette.primary : palette.ink));
        textCol.addView(title);

        if (subText != null) {
            TextView sub = new TextView(context);
            sub.setText(subText);
            sub.setTextSize(12.5f);
            sub.setTextColor(palette.inkSecondary);
            sub.setPadding(0, UiUtil.dp(context, 2), 0, 0);
            textCol.addView(sub);
        }
        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    public static void showSortSheet(Context context, ThemePalette palette,
                                     LibraryFilter.SortField currentField,
                                     LibraryFilter.SortDirection currentDirection,
                                     SortChoiceListener listener) {
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(context);
        title.setText(R.string.sort_title);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        title.setPadding(0, 0, 0, UiUtil.dp(context, 12));
        body.addView(title);

        final LibraryFilter.SortField[] selectedField = {currentField};
        final LibraryFilter.SortDirection[] selectedDir = {currentDirection};

        SegmentedPillView dirSegment = new SegmentedPillView(context);
        dirSegment.setItems(context.getString(R.string.sort_asc), context.getString(R.string.sort_desc));
        dirSegment.setPrimaryIndicator(true);
        dirSegment.setSelectedIndex(currentDirection == LibraryFilter.SortDirection.ASC ? 0 : 1, false);
        dirSegment.applyTheme(palette);
        dirSegment.setOnSelectListener(index -> {
            selectedDir[0] = index == 0 ? LibraryFilter.SortDirection.ASC : LibraryFilter.SortDirection.DESC;
            listener.onSortChanged(selectedField[0], selectedDir[0]);
        });
        LinearLayout.LayoutParams dirLp = new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 40));
        dirLp.bottomMargin = UiUtil.dp(context, 14);
        body.addView(dirSegment, dirLp);

        BottomSheetDialog[] holder = new BottomSheetDialog[1];
        LibraryFilter.SortField[] fields = {
                LibraryFilter.SortField.IMPORTED_AT,
                LibraryFilter.SortField.TITLE,
                LibraryFilter.SortField.ARTIST
        };
        int[] fieldLabels = {R.string.sort_by_added, R.string.sort_by_name, R.string.sort_by_artist};
        for (int i = 0; i < fields.length; i++) {
            LibraryFilter.SortField field = fields[i];
            boolean isSelected = field == currentField;
            View row = buildOptionCard(context, palette,
                    isSelected ? R.drawable.ic_check : R.drawable.ic_sort,
                    context.getString(fieldLabels[i]), null, false, isSelected);
            row.setOnClickListener(v -> {
                UiUtil.hapticTick(v);
                selectedField[0] = field;
                listener.onSortChanged(selectedField[0], selectedDir[0]);
                if (holder[0] != null) holder[0].dismiss();
            });
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i + 1 < fields.length) rowLp.bottomMargin = UiUtil.dp(context, 8);
            body.addView(row, rowLp);
        }

        holder[0] = BottomSheetHelper.create(context, palette, body, 0.35f);
        holder[0].show();
    }
}

package dev.kareoke.prototype.ui.library;

import dev.kareoke.prototype.LibraryRepository;
import dev.kareoke.prototype.TrackEntity;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure filtering and sorting logic for library search, filter chips, and sort options.
 */
public final class LibraryFilter {
    public enum FilterChip {
        ALL,
        ACCOMPANIMENT
    }

    public enum SortField {
        IMPORTED_AT("imported"),
        TITLE("title"),
        ARTIST("artist");

        public final String key;
        SortField(String key) { this.key = key; }

        public static SortField fromKey(String key) {
            if (key != null) {
                for (SortField field : values()) {
                    if (field.key.equals(key)) return field;
                }
            }
            return IMPORTED_AT;
        }
    }

    public enum SortDirection {
        DESC("desc"),
        ASC("asc");

        public final String key;
        SortDirection(String key) { this.key = key; }

        public static SortDirection fromKey(String key) {
            return "asc".equals(key) ? ASC : DESC;
        }
    }

    private LibraryFilter() {}

    public static List<LibraryRepository.TrackListItem> filter(
            List<LibraryRepository.TrackListItem> items,
            String query,
            FilterChip chip) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        String normalizedQuery = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        FilterChip safeChip = chip == null ? FilterChip.ALL : chip;

        List<LibraryRepository.TrackListItem> result = new ArrayList<>();
        for (LibraryRepository.TrackListItem item : items) {
            if (!matchesChip(item, safeChip)) continue;
            if (!matchesQuery(item.track, normalizedQuery)) continue;
            result.add(item);
        }
        return result;
    }

    public static List<LibraryRepository.TrackListItem> sort(
            List<LibraryRepository.TrackListItem> items,
            SortField field,
            SortDirection direction) {
        if (items == null || items.size() <= 1) {
            return items == null ? Collections.emptyList() : new ArrayList<>(items);
        }
        SortField safeField = field == null ? SortField.IMPORTED_AT : field;
        SortDirection safeDir = direction == null ? SortDirection.DESC : direction;
        Collator collator = Collator.getInstance(Locale.CHINA);
        collator.setStrength(Collator.SECONDARY);

        List<LibraryRepository.TrackListItem> sorted = new ArrayList<>(items);
        Comparator<LibraryRepository.TrackListItem> cmp = (a, b) -> {
            TrackEntity ta = a.track;
            TrackEntity tb = b.track;
            int primary = 0;
            switch (safeField) {
                case TITLE:
                    primary = compareText(collator, ta.title, tb.title);
                    if (safeDir == SortDirection.DESC) primary = -primary;
                    break;
                case ARTIST:
                    boolean emptyA = ta.artist == null || ta.artist.isBlank();
                    boolean emptyB = tb.artist == null || tb.artist.isBlank();
                    if (emptyA != emptyB) return emptyA ? 1 : -1;
                    if (!emptyA) {
                        primary = compareText(collator, ta.artist, tb.artist);
                        if (safeDir == SortDirection.DESC) primary = -primary;
                    }
                    if (primary == 0) {
                        primary = compareText(collator, ta.title, tb.title);
                        if (safeDir == SortDirection.DESC) primary = -primary;
                    }
                    break;
                case IMPORTED_AT:
                default:
                    primary = Long.compare(ta.importedAt, tb.importedAt);
                    if (safeDir == SortDirection.DESC) primary = -primary;
                    break;
            }
            if (primary != 0) return primary;
            int byTitle = compareText(collator, ta.title, tb.title);
            if (byTitle != 0) return byTitle;
            return ta.id.compareTo(tb.id);
        };
        sorted.sort(cmp);
        return sorted;
    }

    private static int compareText(Collator collator, String a, String b) {
        String sa = a == null ? "" : a;
        String sb = b == null ? "" : b;
        int res = collator.compare(sa, sb);
        return res != 0 ? res : sa.compareToIgnoreCase(sb);
    }

    private static boolean matchesChip(LibraryRepository.TrackListItem item, FilterChip chip) {
        if (chip == FilterChip.ACCOMPANIMENT) {
            return item.hasAccompaniment;
        }
        return true;
    }

    private static boolean matchesQuery(TrackEntity track, String normalizedQuery) {
        if (normalizedQuery.isEmpty()) return true;
        if (contains(track.title, normalizedQuery)) return true;
        if (contains(track.artist, normalizedQuery)) return true;
        return contains(track.displayName, normalizedQuery);
    }

    private static boolean contains(String field, String normalizedQuery) {
        return field != null && field.toLowerCase(Locale.ROOT).contains(normalizedQuery);
    }
}

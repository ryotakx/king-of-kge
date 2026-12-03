package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.library.LibraryFilter;
import dev.kareoke.prototype.ui.practice.VocalMixHelper;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class UiLogicTest {
    private static LibraryRepository.TrackListItem item(
            String id, String title, String artist, boolean accomp, double semitones, double speed, boolean loop) {
        TrackEntity entity = new TrackEntity(
                id, id, title + ".flac", title, artist,
                "tracks/" + id + ".flac", "flac", 44100, 2, 44100 * 185L, 1024, 1L);
        return new LibraryRepository.TrackListItem(entity, accomp, true, semitones, speed, loop, 10L);
    }

    @Test public void libraryFilterMatchesQueryAndChips() {
        List<LibraryRepository.TrackListItem> tracks = Arrays.asList(
                item("1", "打上花火", "DAOKO × 米津玄师", true, -2, 0.90, false),
                item("2", "红豆", "王菲", true, 0, 1.00, false),
                item("3", "Lemon", "米津玄师", false, 1, 1.00, true)
        );

        assertEquals(3, LibraryFilter.filter(tracks, "", LibraryFilter.FilterChip.ALL).size());
        assertEquals(2, LibraryFilter.filter(tracks, "", LibraryFilter.FilterChip.ACCOMPANIMENT).size());

        List<LibraryRepository.TrackListItem> yonezu =
                LibraryFilter.filter(tracks, "米津", LibraryFilter.FilterChip.ALL);
        assertEquals(2, yonezu.size());

        List<LibraryRepository.TrackListItem> daokoAccomp =
                LibraryFilter.filter(tracks, "打上", LibraryFilter.FilterChip.ACCOMPANIMENT);
        assertEquals(1, daokoAccomp.size());
        assertEquals("1", daokoAccomp.get(0).track.id);

        assertEquals(0, LibraryFilter.filter(tracks, "不存在", LibraryFilter.FilterChip.ALL).size());
    }

    @Test public void themePalettesProvideDistinctLightAndDarkContrast() {
        for (AppTheme theme : AppTheme.values()) {
            ThemePalette light = ThemePalette.resolve(theme, false);
            ThemePalette dark = ThemePalette.resolve(theme, true);
            assertFalse(light.isDark);
            assertTrue(dark.isDark);
            assertNotEquals(light.bg, dark.bg);
            assertNotEquals(light.primary, dark.primary);
            assertTrue("Light ink contrast too low for " + theme, contrastRatio(light.ink, light.surface) >= 7.0);
            assertTrue("Dark ink contrast too low for " + theme, contrastRatio(dark.ink, dark.surface) >= 7.0);
            assertTrue("Light primary on surface contrast too low for " + theme, contrastRatio(light.primary, light.surface) >= 4.5);
            assertTrue("Dark primary on surface contrast too low for " + theme, contrastRatio(dark.primary, dark.surface) >= 4.5);
        }
    }

    @Test public void metadataParserSplitsCleansAndPrefersTags() {
        TrackMetadataParser.Parsed fromFile =
                TrackMetadataParser.parseFilename("Daoko,米津玄師 - 打上花火.flac");
        assertEquals("打上花火", fromFile.title);
        assertEquals("Daoko / 米津玄師", fromFile.artist);

        // macOS NFD decomposed kana -> NFC
        TrackMetadataParser.Parsed nfd =
                TrackMetadataParser.parseFilename("す\u3099っと真夜中て\u3099いいのに。 - 秒針を噛む");
        assertEquals("秒針を噛む", nfd.title);
        assertEquals("ずっと真夜中でいいのに。", nfd.artist);

        // Keeps - Live or parentheses in title, preserves dots in non-audio names
        TrackMetadataParser.Parsed live =
                TrackMetadataParser.parseFilename("张学友 - 听海 (Live)");
        assertEquals("听海 (Live)", live.title);
        assertEquals("张学友", live.artist);

        TrackMetadataParser.Parsed dotted =
                TrackMetadataParser.parseFilename("Mrs. GREEN APPLE - ケセラセラ.flac.ncm");
        assertEquals("ケセラセラ", dotted.title);
        assertEquals("Mrs. GREEN APPLE", dotted.artist);

        // Embedded tags take priority when valid; unknown placeholders fall back to filename
        TrackMetadataParser.Parsed tags = TrackMetadataParser.resolve(
                "真っ白", "藤井風", "ignored.flac");
        assertEquals("真っ白", tags.title);
        assertEquals("藤井風", tags.artist);

        TrackMetadataParser.Parsed unknownTags = TrackMetadataParser.resolve(
                "", "<unknown>", "方大同 - 红豆.flac");
        assertEquals("红豆", unknownTags.title);
        assertEquals("方大同", unknownTags.artist);
    }

    @Test public void formattingHelpersHandleBoundaries() {
        assertEquals("03:05", UiUtil.formatDuration(44100L * 185, 44100));
        assertEquals("00:00", UiUtil.formatDuration(-10, 44100));
        assertEquals("01:02.50", UiUtil.formatTimeExact(44100L * 62 + 22050, 44100));
        assertEquals("原调", UiUtil.formatSemitones(0));
        assertEquals("升 3 半音", UiUtil.formatSemitones(3));
        assertEquals("降 2 半音", UiUtil.formatSemitones(-2));
        assertEquals("", UiUtil.formatTrackBadgeSummary(0, 1.0));
        assertEquals("降2 · 0.85×", UiUtil.formatTrackBadgeSummary(-2, 0.85));
        assertEquals("512 B", UiUtil.formatBytes(512));
        assertEquals("1.5 MB", UiUtil.formatBytes(1536L * 1024L));
    }

    @Test public void vocalMixHelperHandlesConversionsAndCycling() {
        assertEquals(0.0f, VocalMixHelper.clampMix(Float.NaN), 0.0f);
        assertEquals(0.0f, VocalMixHelper.clampMix(-0.5f), 0.0f);
        assertEquals(1.0f, VocalMixHelper.clampMix(1.5f), 0.0f);
        assertEquals(0, VocalMixHelper.clampVocalPercent(-5));
        assertEquals(100, VocalMixHelper.clampVocalPercent(150));
        assertEquals(VocalMixHelper.DEFAULT_HALF_MIC_VOCAL_PERCENT, VocalMixHelper.clampHalfMicPercent(0));
        assertEquals(VocalMixHelper.DEFAULT_HALF_MIC_VOCAL_PERCENT, VocalMixHelper.clampHalfMicPercent(100));
        assertEquals(25, VocalMixHelper.clampHalfMicPercent(25));

        assertEquals(0.0f, VocalMixHelper.mixFromVocalPercent(100), 0.0001f);
        assertEquals(0.70f, VocalMixHelper.mixFromVocalPercent(30), 0.0001f);
        assertEquals(1.0f, VocalMixHelper.mixFromVocalPercent(0), 0.0001f);
        assertEquals(100, VocalMixHelper.vocalPercentFromMix(0.0f));
        assertEquals(30, VocalMixHelper.vocalPercentFromMix(0.70f));
        assertEquals(0, VocalMixHelper.vocalPercentFromMix(1.0f));

        // 3-state cycle: Original -> Preferred Half-mic -> Pure Accomp -> Original
        assertEquals(30, VocalMixHelper.nextCycleVocalPercent(100, 30));
        assertEquals(45, VocalMixHelper.nextCycleVocalPercent(100, 45));
        assertEquals(0, VocalMixHelper.nextCycleVocalPercent(45, 45));
        assertEquals(100, VocalMixHelper.nextCycleVocalPercent(0, 45));

        assertEquals(0, VocalMixHelper.modeIndexFromVocalPercent(100));
        assertEquals(1, VocalMixHelper.modeIndexFromVocalPercent(30));
        assertEquals(2, VocalMixHelper.modeIndexFromVocalPercent(0));

        assertEquals("原唱", VocalMixHelper.pillLabel(100));
        assertEquals("半开 30%", VocalMixHelper.pillLabel(30));
        assertEquals("纯伴奏", VocalMixHelper.pillLabel(0));
        assertEquals("", VocalMixHelper.miniPlayerBadge(100));
        assertEquals("半开 25%", VocalMixHelper.miniPlayerBadge(25));
        assertEquals("纯伴奏", VocalMixHelper.miniPlayerBadge(0));
        assertEquals("原声 30% · 伴奏 70%", VocalMixHelper.readoutLabel(30));
    }

    @Test public void libraryFilterSortsByTitleArtistAndImportedAt() {
        LibraryRepository.TrackListItem first = new LibraryRepository.TrackListItem(
                new TrackEntity("a", "a", "B.flac", "Beta", "Zed", "tracks/a.flac", "flac", 44100, 2, 1000L, 100L, 100L),
                false, false, 0, 1.0, false, 0L);
        LibraryRepository.TrackListItem second = new LibraryRepository.TrackListItem(
                new TrackEntity("b", "b", "A.flac", "Alpha", "", "tracks/b.flac", "flac", 44100, 2, 1000L, 100L, 300L),
                false, false, 0, 1.0, false, 0L);
        LibraryRepository.TrackListItem third = new LibraryRepository.TrackListItem(
                new TrackEntity("c", "c", "C.flac", "Gamma", "Amy", "tracks/c.flac", "flac", 44100, 2, 1000L, 100L, 200L),
                false, false, 0, 1.0, false, 0L);
        List<LibraryRepository.TrackListItem> raw = Arrays.asList(first, second, third);

        List<LibraryRepository.TrackListItem> addedDesc = LibraryFilter.sort(
                raw, LibraryFilter.SortField.IMPORTED_AT, LibraryFilter.SortDirection.DESC);
        assertEquals(Arrays.asList("b", "c", "a"),
                Arrays.asList(addedDesc.get(0).track.id, addedDesc.get(1).track.id, addedDesc.get(2).track.id));

        List<LibraryRepository.TrackListItem> titleAsc = LibraryFilter.sort(
                raw, LibraryFilter.SortField.TITLE, LibraryFilter.SortDirection.ASC);
        assertEquals(Arrays.asList("b", "a", "c"),
                Arrays.asList(titleAsc.get(0).track.id, titleAsc.get(1).track.id, titleAsc.get(2).track.id));

        List<LibraryRepository.TrackListItem> artistAsc = LibraryFilter.sort(
                raw, LibraryFilter.SortField.ARTIST, LibraryFilter.SortDirection.ASC);
        assertEquals(Arrays.asList("c", "a", "b"),
                Arrays.asList(artistAsc.get(0).track.id, artistAsc.get(1).track.id, artistAsc.get(2).track.id));

        List<LibraryRepository.TrackListItem> artistDesc = LibraryFilter.sort(
                raw, LibraryFilter.SortField.ARTIST, LibraryFilter.SortDirection.DESC);
        assertEquals(Arrays.asList("a", "c", "b"),
                Arrays.asList(artistDesc.get(0).track.id, artistDesc.get(1).track.id, artistDesc.get(2).track.id));
    }

    private static double contrastRatio(int fg, int bg) {
        double l1 = luminance(fg);
        double l2 = luminance(bg);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double luminance(int argb) {
        double r = linearize(((argb >> 16) & 0xFF) / 255.0);
        double g = linearize(((argb >> 8) & 0xFF) / 255.0);
        double b = linearize((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}

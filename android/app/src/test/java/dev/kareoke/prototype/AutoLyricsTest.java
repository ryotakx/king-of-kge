package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.Test;

public final class AutoLyricsTest {
    @Test public void detectsJapaneseAndRejectsChineseEnglishKorean() {
        String jp = "[00:00.00] 作词 : 米津玄師\n"
                + "[00:01.00]夢ならばどれほどよかったでしょう\n"
                + "[00:06.00]未だにあなたのことを夢にみる\n"
                + "[00:12.00]忘れた物を取りに帰るように\n";
        assertTrue(JapaneseDetector.isJapaneseLyrics(jp));

        String cn = "[00:01.00]还没好好的感受\n"
                + "[00:05.00]雪花绽放的气候\n"
                + "[00:10.00]我们一起颤抖 会更明白\n"
                + "[00:15.00]什么是温柔\n";
        assertFalse(JapaneseDetector.isJapaneseLyrics(cn));

        String cnWithSingleNo = "[00:01.00]我的世界里の一点星光\n"
                + "[00:05.00]还没有来得及告别\n"
                + "[00:10.00]转身却走过春秋冬夏\n";
        assertFalse(JapaneseDetector.isJapaneseLyrics(cnWithSingleNo));

        String en = "[00:01.00]Hello from the other side\n"
                + "[00:05.00]I must have called a thousand times\n";
        assertFalse(JapaneseDetector.isJapaneseLyrics(en));

        String kr = "[00:01.00]사랑을 했다 우리가 만나\n"
                + "[00:05.00]지우지 못할 추억이 됐다\n";
        assertFalse(JapaneseDetector.isJapaneseLyrics(kr));
    }

    @Test public void validatesTitleDurationVersionAndArtistGates() {
        assertFalse(LyricsFetcher.isSearchableTitle(""));
        assertFalse(LyricsFetcher.isSearchableTitle("12345"));
        assertFalse(LyricsFetcher.isSearchableTitle("Track 01"));
        assertTrue(LyricsFetcher.isSearchableTitle("mabataki"));
        assertTrue(LyricsFetcher.isSearchableTitle("怪獣"));

        assertTrue(LyricsFetcher.scoreCandidate("Lemon", "米津玄師", 256.0,
                "Lemon", "米津玄師", 256.5) > 0);
        // Duration outside max(5s, 4%) -> rejected
        assertTrue(LyricsFetcher.scoreCandidate("Lemon", "米津玄師", 256.0,
                "Lemon", "米津玄師", 280.0) < 0);
        // Unrequested cover/live/remix -> rejected
        assertTrue(LyricsFetcher.scoreCandidate("Lemon", "米津玄師", 256.0,
                "Lemon (Live)", "米津玄師", 256.0) < 0);
        assertTrue(LyricsFetcher.scoreCandidate("晴天", "周杰伦", 269.0,
                "晴天 (翻唱)", "某翻唱", 269.0) < 0);
        // Multi-artist separator match
        assertTrue(LyricsFetcher.scoreCandidate("打上花火", "Daoko / 米津玄師", 289.0,
                "打上花火", "DAOKO, 米津玄師", 289.0) > 0);
    }

    @Test public void validatesLyricsContentAndRejectsInstrumentalOrCreditsOnly() {
        String creditsOnly = "[00:00.00] 作词 : 米津玄師\n[00:01.00] 作曲 : 米津玄師\n[00:02.00] 纯音乐，请欣赏";
        assertFalse(LyricsFetcher.isValidLyricsContent(creditsOnly));

        String valid = "[00:01.00] 何度でも\n[00:03.00] 何度でも叫ぶ\n[00:06.00] この暗い夜の怪獣になっても";
        assertTrue(LyricsFetcher.isValidLyricsContent(valid));
    }

    @Test public void detectsBilingualDuplicateTimestampAndArrowLyrics() {
        String clean = "[00:02.67]夢ならばどれほどよかったでしょう\n"
                + "[00:07.88]未だにあなたのことを夢にみる\n"
                + "[00:13.21]忘れた物を取りに帰るように\n"
                + "[00:18.55]古びた思い出の埃を払う\n";
        assertFalse(LyricsFetcher.looksBilingualOrNoisyLyrics(clean));

        String duplicateTs = "[00:02.67]夢ならばどれほどよかったでしょう\n"
                + "[00:02.67]Nếu tất cả chỉ là một giấc mơ thì thật tốt biết bao\n"
                + "[00:07.88]未だにあなたのことを夢にみる\n"
                + "[00:07.88]Cho đến bây giờ tôi vẫn thấy hình bóng của em\n";
        assertTrue(LyricsFetcher.looksBilingualOrNoisyLyrics(duplicateTs));

        String arrowCredits = "[00:01.00]Bài hát: Lemon → Yonezu Kenshi\n"
                + "[00:05.00]夢ならば → Giá như là mơ\n"
                + "[00:10.00]未だに → Vẫn còn\n"
                + "[00:15.00]戻らない → Không quay lại\n";
        assertTrue(LyricsFetcher.looksBilingualOrNoisyLyrics(arrowCredits));
    }

    @Test public void alignsRomajiWithKangxiNfkcAndTimestampFallback() {
        // Local uses standard 心/黒 while NetEase uses Kangxi radicals ⼼ (U+2F3C) and ⿊ (U+2FCB)
        List<LrcParser.Line> local = LrcParser.parse(
                "[00:15.00]真っ白な心に惹かれ\n"
                + "[00:22.70]真実をさまよえば\n"
                + "[00:30.40]真っ黒なところはぶち抜かれ\n"
                + "[00:38.20]真新しい風に抱かれた\n");
        String neLrc = "[00:15.042]真っ白な⼼に惹かれ\n"
                + "[00:22.763]真実をさまよえば\n"
                + "[00:30.463]真っ⿊なところはぶち抜かれ\n"
                + "[00:38.219]真新しい風にまた抱かれた\n";
        String neRoma = "[00:15.042] ma sshi ro na ko ko ro ni hi ka re\n"
                + "[00:22.763] shi nn ji tsu wo sa ma yo e ba\n"
                + "[00:30.463] ma kku ro na to ko ro wa bu chi nu ka re\n"
                + "[00:38.219] ma a ta ra shi i ka ze ni ma ta da ka re ta \n";

        Map<String, String> aligned = RomajiAligner.align(local, neLrc, neRoma);
        assertEquals(4, aligned.size());
        assertEquals("ma sshi ro na ko ko ro ni hi ka re", aligned.get("真っ白な心に惹かれ"));
        assertEquals("ma kku ro na to ko ro wa bu chi nu ka re", aligned.get("真っ黒なところはぶち抜かれ"));
        // Line 4 differs slightly ("また") -> matched via ±1500ms timestamp fallback
        assertEquals("ma a ta ra shi i ka ze ni ma ta da ka re ta", aligned.get("真新しい風に抱かれた"));
    }

    @Test public void rejectsAlignmentBelowCoverageGate() {
        List<LrcParser.Line> local = LrcParser.parse(
                "[00:10.00]一番目の行です\n"
                + "[00:20.00]二番目の行です\n"
                + "[00:30.00]三番目の行です\n"
                + "[00:40.00]四番目の行です\n"
                + "[00:50.00]五番目の行です\n"
                + "[01:00.00]六番目の行です\n");
        // Only 2 of 6 lines match -> below min 3 lines and 40%
        String neLrc = "[00:10.00]一番目の行です\n[00:20.00]二番目の行です\n";
        String neRoma = "[00:10.00]ichiban\n[00:20.00]niban\n";
        assertTrue(RomajiAligner.align(local, neLrc, neRoma).isEmpty());
    }

    @Test public void serializesAndStoresCanonicalRomajiJson() throws Exception {
        TreeMap<String, String> lines = new TreeMap<>();
        lines.put("叫ぶ", "sa ke bu");
        lines.put("何度でも", "na n do de mo");
        String json = RomajiStore.serializeCanonical("netease", lines);
        assertTrue(json.contains("\"version\":1"));
        assertTrue(json.contains("\"source\":\"netease\""));
        assertTrue(json.indexOf("何度でも") < json.indexOf("叫ぶ"));

        File dir = Files.createTempDirectory("kareoke-romaji-test").toFile();
        try {
            RomajiStore.saveIn(dir, "track-1", "netease", lines);
            assertTrue(RomajiStore.existsIn(dir, "track-1"));
            String saved = new String(
                    Files.readAllBytes(RomajiStore.fileIn(dir, "track-1").toPath()),
                    StandardCharsets.UTF_8);
            assertEquals(json, saved);
            RomajiStore.deleteIn(dir, "track-1");
            assertFalse(RomajiStore.existsIn(dir, "track-1"));
        } finally {
            dir.delete();
        }
    }
}

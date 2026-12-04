package dev.kareoke.prototype;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Aligns NetEase line-level romalrc entries to local lyric lines using NFKC text normalization
 * and timestamp proximity fallback with a 40% Japanese-line coverage gate.
 */
public final class RomajiAligner {
    private static final long PAIR_TOLERANCE_MS = 50;
    private static final long FALLBACK_TOLERANCE_MS = 1500;
    private static final int MIN_MATCHED_LINES = 3;
    private static final double MIN_COVERAGE_RATIO = 0.40;

    private static final class TimedRomaji {
        final long timeMs;
        final String romaji;

        TimedRomaji(long timeMs, String romaji) {
            this.timeMs = timeMs;
            this.romaji = romaji;
        }
    }

    private RomajiAligner() {}

    public static String normalizeLyricLine(String text) {
        if (text == null) return "";
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(nfkc.length());
        for (int i = 0; i < nfkc.length(); ) {
            int cp = nfkc.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    public static String cleanRomaji(String text) {
        if (text == null) return "";
        return text.trim().replaceAll("\\s+", " ");
    }

    public static List<LrcParser.Line> extractLyricLines(String rawText) {
        if (rawText == null || rawText.isBlank()) return java.util.Collections.emptyList();
        String normalizedText = PeerLyrics.lyricsText(rawText);
        List<LrcParser.Line> timed = LrcParser.parse(normalizedText);
        if (!timed.isEmpty()) return timed;
        List<LrcParser.Line> plain = new ArrayList<>();
        for (String line : rawText.replace("\uFEFF", "").split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("{")) continue;
            if (JapaneseDetector.isCreditOrMetaLine(trimmed)) continue;
            plain.add(new LrcParser.Line(-1L, trimmed));
        }
        return plain;
    }

    public static Map<String, String> align(List<LrcParser.Line> localLines,
                                            String neteaseLrc,
                                            String neteaseRomalrc) {
        if (localLines == null || localLines.isEmpty()
                || neteaseRomalrc == null || neteaseRomalrc.isBlank()) {
            return java.util.Collections.emptyMap();
        }
        List<LrcParser.Line> neLrcLines = LrcParser.parse(PeerLyrics.lyricsText(
                neteaseLrc == null ? "" : neteaseLrc));
        List<LrcParser.Line> neRomaLines = LrcParser.parse(PeerLyrics.lyricsText(neteaseRomalrc));
        if (neRomaLines.isEmpty()) return java.util.Collections.emptyMap();

        Map<String, String> byNormalizedText = new HashMap<>();
        List<TimedRomaji> timedRomaji = new ArrayList<>(neRomaLines.size());
        boolean[] usedLrc = new boolean[neLrcLines.size()];

        for (LrcParser.Line romaLine : neRomaLines) {
            String cleaned = cleanRomaji(romaLine.text);
            if (cleaned.isEmpty()) continue;
            timedRomaji.add(new TimedRomaji(romaLine.timeMs, cleaned));

            int bestIdx = -1;
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < neLrcLines.size(); i++) {
                if (usedLrc[i]) continue;
                LrcParser.Line lrcLine = neLrcLines.get(i);
                if (JapaneseDetector.isCreditOrMetaLine(lrcLine.text)) continue;
                long diff = Math.abs(lrcLine.timeMs - romaLine.timeMs);
                if (diff <= PAIR_TOLERANCE_MS && diff < bestDiff) {
                    bestDiff = diff;
                    bestIdx = i;
                }
            }
            if (bestIdx >= 0) {
                usedLrc[bestIdx] = true;
                String key = normalizeLyricLine(neLrcLines.get(bestIdx).text);
                if (!key.isEmpty() && !byNormalizedText.containsKey(key)) {
                    byNormalizedText.put(key, cleaned);
                }
            }
        }

        Map<String, String> aligned = new LinkedHashMap<>();
        int totalJapaneseLines = 0;
        int matchedJapaneseLines = 0;

        for (LrcParser.Line localLine : localLines) {
            if (localLine == null || localLine.text == null) continue;
            if (JapaneseDetector.isCreditOrMetaLine(localLine.text)) continue;

            boolean isJp = JapaneseDetector.containsJapaneseChar(localLine.text);
            if (isJp) totalJapaneseLines++;

            String norm = normalizeLyricLine(localLine.text);
            String reading = norm.isEmpty() ? null : byNormalizedText.get(norm);

            if (reading == null && isJp && localLine.timeMs >= 0 && !timedRomaji.isEmpty()) {
                long bestDiff = Long.MAX_VALUE;
                String bestRoma = null;
                for (TimedRomaji candidate : timedRomaji) {
                    long diff = Math.abs(candidate.timeMs - localLine.timeMs);
                    if (diff <= FALLBACK_TOLERANCE_MS && diff < bestDiff) {
                        bestDiff = diff;
                        bestRoma = candidate.romaji;
                    }
                }
                reading = bestRoma;
            }

            if (reading != null && !reading.isEmpty()) {
                aligned.put(localLine.text, reading);
                if (isJp) matchedJapaneseLines++;
            }
        }

        if (totalJapaneseLines == 0 || matchedJapaneseLines < MIN_MATCHED_LINES) {
            return java.util.Collections.emptyMap();
        }
        double coverage = (double) matchedJapaneseLines / totalJapaneseLines;
        if (coverage < MIN_COVERAGE_RATIO) {
            return java.util.Collections.emptyMap();
        }
        return aligned;
    }
}

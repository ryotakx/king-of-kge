package dev.kareoke.prototype;

import java.util.regex.Pattern;

/**
 * Identifies whether lyric body text is primarily Japanese without relying on track titles.
 */
public final class JapaneseDetector {
    private static final Pattern TIMESTAMP = Pattern.compile("\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?\\]");
    private static final Pattern LRC_TAG = Pattern.compile("^\\[(?:ti|ar|al|by|offset|re|ve|length|tool):.*]$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CREDIT_LINE = Pattern.compile(
            "^(?:作[词詞]|作曲|[编編]曲|制作人|混音|母[带帶]|和声|吉[他タ]|贝斯|鼓|弦[乐樂]|监制|统筹|"
                    + "lyricist|lyrics|composer|composed|arranged|arrangement|producer|vocal|mix(?:ing)?|master(?:ing)?|"
                    + "词|曲|詞)\\s*[:：]|^纯音乐[，,、\\s]*请欣赏",
            Pattern.CASE_INSENSITIVE);

    private JapaneseDetector() {}

    public static boolean isCreditOrMetaLine(String rawLine) {
        if (rawLine == null) return true;
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("{")) return true;
        if (LRC_TAG.matcher(trimmed).matches()) return true;
        String stripped = TIMESTAMP.matcher(trimmed).replaceAll("").trim();
        if (stripped.isEmpty()) return true;
        return CREDIT_LINE.matcher(stripped).find();
    }

    public static boolean isJapaneseLyrics(String rawText) {
        if (rawText == null || rawText.isBlank()) return false;
        int kanaCount = 0;
        int hangulCount = 0;
        int letterCount = 0;
        String normalized = PeerLyrics.lyricsText(rawText);
        for (String line : normalized.split("\\r?\\n")) {
            String stripped = TIMESTAMP.matcher(line.trim()).replaceAll("").trim();
            if (stripped.isEmpty() || stripped.startsWith("{")) continue;
            if (LRC_TAG.matcher(line.trim()).matches()) continue;
            if (CREDIT_LINE.matcher(stripped).find()) continue;
            for (int i = 0; i < stripped.length(); ) {
                int cp = stripped.codePointAt(i);
                i += Character.charCount(cp);
                if (isKana(cp)) {
                    kanaCount++;
                    letterCount++;
                } else if (isHangul(cp)) {
                    hangulCount++;
                    letterCount++;
                } else if (Character.isLetter(cp)) {
                    letterCount++;
                }
            }
        }
        return kanaCount >= 8 && letterCount > 0 && ((double) kanaCount / letterCount) >= 0.08
                && kanaCount > hangulCount;
    }

    public static boolean containsJapaneseChar(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isKana(cp) || isIdeograph(cp)) return true;
        }
        return false;
    }

    static boolean isKana(int cp) {
        if (cp == 0x30FC || cp == 0x30FB) return false;
        return (cp >= 0x3040 && cp <= 0x309F) || (cp >= 0x30A0 && cp <= 0x30FF);
    }

    private static boolean isHangul(int cp) {
        return (cp >= 0xAC00 && cp <= 0xD7AF)
                || (cp >= 0x1100 && cp <= 0x11FF)
                || (cp >= 0x3130 && cp <= 0x318F);
    }

    private static boolean isIdeograph(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0xF900 && cp <= 0xFAFF);
    }
}

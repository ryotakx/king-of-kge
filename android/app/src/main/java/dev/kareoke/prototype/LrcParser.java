package dev.kareoke.prototype;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LrcParser {
    public static final class Line {
        public final long timeMs;
        public final String text;

        Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

        private static final Pattern TIMESTAMP = Pattern.compile(
            "\\[(\\d{1,3}):(\\d{2})(?:[\\.:](\\d{1,3}))?\\]");
    private static final Pattern LEADING_STAMPS = Pattern.compile(
            "^\\s*((?:\\[\\d{1,3}:\\d{2}(?:[\\.:]\\d{1,3})?\\]\\s*)+)(.*)$");
    private static final Pattern INLINE_TAG = Pattern.compile(
            "\\[\\d{1,3}:\\d{2}(?:[\\.:]\\d{1,3})?\\]|<\\d{1,3}:\\d{2}(?:[\\.:]\\d{1,3})?>");
    private static final Pattern OFFSET = Pattern.compile(
            "\\[offset:([+-]?\\d+)\\]", Pattern.CASE_INSENSITIVE);

    private LrcParser() {}

    public static List<Line> parse(String source) {
        List<Line> lines = new ArrayList<>();
        long offsetMs = 0;
        String normalized = source == null ? "" : source.replace("\uFEFF", "");
        for (String raw : normalized.split("\\r?\\n")) {
            String value = raw.trim();
            if (value.isEmpty() || value.startsWith("{")) continue;
            Matcher offsetMatcher = OFFSET.matcher(value);
            if (offsetMatcher.find()) {
                try {
                    offsetMs = Math.max(-86_400_000, Math.min(86_400_000, Long.parseLong(offsetMatcher.group(1))));
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            Matcher leading = LEADING_STAMPS.matcher(value);
            if (!leading.matches()) continue;
            Matcher timestamps = TIMESTAMP.matcher(leading.group(1));
            List<Long> times = new ArrayList<>();
            while (timestamps.find()) {
                long minutes = Long.parseLong(timestamps.group(1));
                long seconds = Long.parseLong(timestamps.group(2));
                String fractionText = timestamps.group(3);
                long fractionMs = 0;
                if (fractionText != null) {
                    long fraction = Long.parseLong(fractionText);
                    if (fractionText.length() == 1) fractionMs = fraction * 100;
                    else if (fractionText.length() == 2) fractionMs = fraction * 10;
                    else fractionMs = fraction;
                }
                times.add(minutes * 60_000 + seconds * 1000 + fractionMs);
            }
            if (times.isEmpty()) continue;
            String text = INLINE_TAG.matcher(leading.group(2)).replaceAll("").trim();
            if (text.isEmpty()) continue;
            for (long time : times) {
                lines.add(new Line(Math.max(0, time + offsetMs), text));
            }
        }
        lines.sort(Comparator.comparingLong(line -> line.timeMs));
        return lines;
    }

    public static List<Line> parseStored(LyricsEntity lyrics) {
        return shift(parse("peer".equals(lyrics.origin) ? PeerLyrics.lyricsText(lyrics.rawText) : lyrics.rawText),
                lyrics.offsetMs);
    }

    public static List<Line> shift(List<Line> source, long offsetMs) {
        if (offsetMs == 0) return source;
        List<Line> shifted = new ArrayList<>(source.size());
        for (Line line : source) {
            shifted.add(new Line(Math.max(0, line.timeMs + offsetMs), line.text));
        }
        shifted.sort(Comparator.comparingLong(line -> line.timeMs));
        return shifted;
    }

    static String normalizedMatchName(String name) {
        if (name == null) return "";
        String value = java.text.Normalizer.normalize(name,
                java.text.Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0) value = value.substring(slash + 1);
        int dot = value.lastIndexOf('.');
        if (dot > 0) value = value.substring(0, dot);
        return value.replaceAll("\\s+", " ");
    }
}

package dev.kareoke.prototype;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Extracts clean song title and artist from embedded audio tags and filenames.
 */
public final class TrackMetadataParser {
    public static final class Parsed {
        public final String title;
        public final String artist;

        public Parsed(String title, String artist) {
            this.title = title;
            this.artist = artist;
        }
    }

    private static final String[] AUDIO_EXTENSIONS = {
            ".ncm", ".flac", ".mp3", ".m4a", ".aac", ".wav"
    };

    private TrackMetadataParser() {}

    public static Parsed resolve(String embeddedTitle, String embeddedArtist, String displayName) {
        String cleanEmbeddedTitle = cleanTagValue(embeddedTitle);
        String cleanEmbeddedArtist = normalizeArtist(embeddedArtist);
        Parsed fromName = parseFilename(displayName);

        if (!cleanEmbeddedTitle.isEmpty() && cleanEmbeddedArtist != null) {
            return new Parsed(cleanEmbeddedTitle, cleanEmbeddedArtist);
        }
        if (!cleanEmbeddedTitle.isEmpty()) {
            Parsed splitTitle = splitArtistAndTitle(cleanEmbeddedTitle);
            if (splitTitle.artist != null) {
                return splitTitle;
            }
            return new Parsed(cleanEmbeddedTitle, fromName.artist);
        }
        if (cleanEmbeddedArtist != null) {
            return new Parsed(fromName.title, cleanEmbeddedArtist);
        }
        return fromName;
    }

    public static Parsed parseFilename(String displayName) {
        String stripped = normalizeText(stripAudioExtension(displayName));
        if (stripped.isEmpty()) {
            return new Parsed(LocaleUtil.appStr(R.string.track_untitled, "Untitled track"), null);
        }
        return splitArtistAndTitle(stripped);
    }

    public static String stripAudioExtension(String name) {
        if (name == null) return "";
        String current = name.trim();
        boolean stripped;
        do {
            stripped = false;
            String lower = current.toLowerCase(Locale.ROOT);
            for (String ext : AUDIO_EXTENSIONS) {
                if (lower.endsWith(ext) && current.length() > ext.length()) {
                    current = current.substring(0, current.length() - ext.length()).trim();
                    stripped = true;
                    break;
                }
            }
        } while (stripped);
        return current;
    }

    public static String normalizeText(String raw) {
        if (raw == null) return "";
        String nfc = Normalizer.normalize(raw, Normalizer.Form.NFC);
        return nfc.replaceAll("\\s+", " ").trim();
    }

    public static String normalizeArtist(String raw) {
        String cleaned = cleanTagValue(raw);
        if (cleaned.isEmpty()) return null;
        String joined = cleaned
                .replaceAll("\\s*[,，、;；]+\\s*", " / ")
                .replaceAll("\\s*/\\s*", " / ")
                .replaceAll("^\\s*/\\s*|\\s*/\\s*$", "")
                .trim();
        return joined.isEmpty() ? null : joined;
    }

    private static Parsed splitArtistAndTitle(String text) {
        int sepIdx = -1;
        int sepLen = 0;
        String[] separators = {" - ", " – ", " — "};
        for (String sep : separators) {
            int idx = text.indexOf(sep);
            if (idx > 0 && (sepIdx < 0 || idx < sepIdx)) {
                sepIdx = idx;
                sepLen = sep.length();
            }
        }
        if (sepIdx > 0 && sepIdx + sepLen < text.length()) {
            String left = text.substring(0, sepIdx).trim();
            String right = normalizeText(text.substring(sepIdx + sepLen));
            String artist = normalizeArtist(left);
            if (artist != null && !right.isEmpty()) {
                return new Parsed(right, artist);
            }
        }
        return new Parsed(text, null);
    }

    private static String cleanTagValue(String raw) {
        String text = normalizeText(raw);
        if (text.isEmpty()) return "";
        String lower = text.toLowerCase(Locale.ROOT);
        if ("<unknown>".equals(lower) || "unknown".equals(lower)
                || "unknown artist".equals(lower) || "未知歌手".equals(text)) {
            return "";
        }
        return text;
    }
}

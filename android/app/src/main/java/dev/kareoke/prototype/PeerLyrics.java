package dev.kareoke.prototype;

import java.text.Normalizer;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

final class PeerLyrics {
    private PeerLyrics() {}

    static String lyricsText(String raw) {
        StringBuilder body = new StringBuilder();
        for (String line : Normalizer.normalize(raw.replace("\uFEFF", "").replace("\r\n", "\n"),
                Normalizer.Form.NFC).split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (body.length() != 0) body.append('\n');
            body.append(neteaseLine(trimmed));
        }
        return body.toString();
    }

    private static String neteaseLine(String input) {
        if (!input.startsWith("{")) return input;
        try {
            JSONObject line = new JSONObject(input);
            Object value = line.opt("t");
            JSONArray words = line.optJSONArray("c");
            if (!(value instanceof Number n) || words == null) return input;
            long time = n.longValue();
            if (time < 0 || time > 59_999_999) return input;
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < words.length(); i++) {
                Object element = words.getJSONObject(i).opt("tx");
                if (element instanceof String token) text.append(token);
            }
            return (String.format(Locale.ROOT, "[%02d:%02d.%03d]", time / 60_000, time / 1000 % 60, time % 1000)
                    + text).trim();
        } catch (org.json.JSONException ignored) { return input; }
    }

}

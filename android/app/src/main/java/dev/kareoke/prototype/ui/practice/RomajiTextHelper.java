package dev.kareoke.prototype.ui.practice;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ReplacementSpan;
import dev.kareoke.prototype.LrcParser;
import dev.kareoke.prototype.RomajiStore;
import dev.kareoke.prototype.TrackEntity;
import dev.kareoke.prototype.ui.UiUtil;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Loads bundled phrase-aligned romaji assets for Japanese tracks and builds spans.
 */
public final class RomajiTextHelper {
    public static final class Assets {
        public final JSONObject lines;
        public final JSONObject aligned;
        public final boolean available;

        Assets(JSONObject lines, JSONObject aligned, boolean available) {
            this.lines = lines;
            this.aligned = aligned;
            this.available = available;
        }
    }

    private RomajiTextHelper() {}

    public static Assets load(Context context, TrackEntity track, List<LrcParser.Line> lyricLines) {
        if (track == null) {
            return new Assets(new JSONObject(), new JSONObject(), false);
        }
        JSONObject lines = new JSONObject();
        JSONObject aligned = new JSONObject();
        if (RomajiStore.exists(context, track.id)) {
            lines = RomajiStore.loadLines(context, track.id);
            aligned = RomajiStore.loadAligned(context, track.id);
        } else if (track.contentSha256 != null && track.contentSha256.matches("[0-9a-f]{64}")) {
            lines = readAsset(context, "romaji/" + track.contentSha256 + ".json");
            aligned = readAsset(context, "romaji/" + track.contentSha256 + ".aligned.json");
        }
        boolean available = false;
        if (lyricLines != null) {
            for (LrcParser.Line line : lyricLines) {
                if (lines.has(line.text) || aligned.has(line.text)) {
                    available = true;
                    break;
                }
            }
        }
        return new Assets(lines, aligned, available);
    }

    public static Assets loadForPlain(Context context, TrackEntity track, List<String> plainLines) {
        if (track == null || plainLines == null || plainLines.isEmpty()) {
            return new Assets(new JSONObject(), new JSONObject(), false);
        }
        JSONObject lines = new JSONObject();
        JSONObject aligned = new JSONObject();
        if (RomajiStore.exists(context, track.id)) {
            lines = RomajiStore.loadLines(context, track.id);
            aligned = RomajiStore.loadAligned(context, track.id);
        } else if (track.contentSha256 != null && track.contentSha256.matches("[0-9a-f]{64}")) {
            lines = readAsset(context, "romaji/" + track.contentSha256 + ".json");
            aligned = readAsset(context, "romaji/" + track.contentSha256 + ".aligned.json");
        }
        boolean available = false;
        for (String line : plainLines) {
            if (lines.has(line) || aligned.has(line)) {
                available = true;
                break;
            }
        }
        return new Assets(lines, aligned, available);
    }

    public static CharSequence formatLine(Context context, String text, Assets assets,
                                          boolean showRomaji, int readingColor) {
        if (!showRomaji || assets == null || !assets.available) {
            return text;
        }
        String reading = assets.lines.optString(text, "");
        JSONArray words = assets.aligned.optJSONArray(text);
        if (words != null) {
            SpannableString alignedText = alignedLyric(context, text, words, readingColor);
            if (alignedText != null) return alignedText;
        }
        if (reading.isEmpty()) return text;

        SpannableString display = new SpannableString(text + "\n" + reading);
        int start = text.length() + 1;
        display.setSpan(new AbsoluteSizeSpan(13, true), start, display.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int muted = (readingColor & 0x00FFFFFF) | (Math.round(0.78f * 255) << 24);
        display.setSpan(new ForegroundColorSpan(muted), start, display.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return display;
    }

    private static SpannableString alignedLyric(Context context, String original,
                                              JSONArray words, int readingColor) {
        SpannableString text = new SpannableString(original);
        int offset = 0;
        float scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        int gap = UiUtil.dp(context, 5);
        for (int i = 0; i < words.length(); i++) {
            JSONArray pair = words.optJSONArray(i);
            if (pair == null || pair.length() != 2) return null;
            String surface = pair.optString(0, "");
            String reading = pair.optString(1, "");
            if (surface.isEmpty() || !original.startsWith(surface, offset)) return null;
            if (!reading.isEmpty()) {
                text.setSpan(new RomajiSpan(reading, scaledDensity, gap, readingColor),
                        offset, offset + surface.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            offset += surface.length();
        }
        return offset == original.length() ? text : null;
    }

    private static JSONObject readAsset(Context context, String path) {
        try (InputStream input = context.getAssets().open(path)) {
            byte[] buffer = new byte[4096];
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return new JSONObject(output.toString(StandardCharsets.UTF_8.name()));
        } catch (IOException | JSONException ignored) {
            return new JSONObject();
        }
    }

    private static final class RomajiSpan extends ReplacementSpan {
        private final String reading;
        private final float readingSize;
        private final int gap;
        private final int readingColor;

        RomajiSpan(String reading, float scaledDensity, int gap, int readingColor) {
            this.reading = reading;
            this.readingSize = 13 * scaledDensity;
            this.gap = gap;
            this.readingColor = readingColor;
        }

        private Paint readingPaint(Paint source) {
            Paint paint = new Paint(source);
            paint.setTextSize(readingSize);
            paint.setAlpha(Math.round(source.getAlpha() * 0.78f));
            return paint;
        }

        @Override public int getSize(Paint paint, CharSequence text, int start, int end,
                                     Paint.FontMetricsInt fm) {
            Paint small = readingPaint(paint);
            if (fm != null) {
                Paint.FontMetricsInt base = paint.getFontMetricsInt();
                Paint.FontMetricsInt roman = small.getFontMetricsInt();
                fm.ascent = base.ascent;
                fm.top = base.top;
                fm.descent = base.descent + gap + (roman.descent - roman.ascent);
                fm.bottom = Math.max(fm.descent, base.bottom + gap + (roman.descent - roman.ascent));
            }
            return (int) Math.ceil(Math.max(
                    paint.measureText(text, start, end),
                    small.measureText(reading))) + gap;
        }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                                   float x, int top, int y, int bottom, Paint paint) {
            Paint small = readingPaint(paint);
            float width = getSize(paint, text, start, end, null) - gap;
            canvas.drawText(text, start, end,
                    x + (width - paint.measureText(text, start, end)) / 2f, y, paint);
            Paint.FontMetricsInt base = paint.getFontMetricsInt();
            Paint.FontMetricsInt roman = small.getFontMetricsInt();
            canvas.drawText(reading,
                    x + (width - small.measureText(reading)) / 2f,
                    y + base.descent + gap - roman.ascent, small);
        }
    }
}

package dev.kareoke.prototype;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * File-backed romaji storage under filesDir/romaji/<trackId>.json (zero Room migration).
 */
public final class RomajiStore {
    public static final int MAX_BYTES = 512 * 1024;
    private static final String DIR_NAME = "romaji";

    private RomajiStore() {}

    public static File directory(Context context) {
        return new File(context.getFilesDir(), DIR_NAME);
    }

    public static File fileFor(Context context, String trackId) {
        return fileIn(directory(context), trackId);
    }

    static File fileIn(File dir, String trackId) {
        if (trackId == null || trackId.isBlank()
                || trackId.contains("/") || trackId.contains("\\") || trackId.contains("..")) {
            throw new IllegalArgumentException("Invalid trackId");
        }
        return new File(dir, trackId + ".json");
    }

    public static boolean exists(Context context, String trackId) {
        return existsIn(directory(context), trackId);
    }

    static boolean existsIn(File dir, String trackId) {
        try {
            File file = fileIn(dir, trackId);
            return file.isFile() && file.length() > 0 && file.length() <= MAX_BYTES;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static void save(Context context, String trackId, String source, Map<String, String> lines)
            throws IOException {
        saveIn(directory(context), trackId, source, lines);
    }

    static void saveIn(File dir, String trackId, String source, Map<String, String> lines)
            throws IOException {
        if (lines == null || lines.isEmpty()) throw new IOException("Empty romaji map");
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : lines.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            String key = entry.getKey();
            String value = entry.getValue().trim();
            if (!key.isEmpty() && !value.isEmpty()) {
                sorted.put(key, value);
            }
        }
        if (sorted.isEmpty()) throw new IOException("Empty romaji entries");
        String json = serializeCanonical(source == null || source.isBlank() ? "netease" : source, sorted);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Romaji payload exceeds 512 KiB");
        writeAtomic(dir, trackId, bytes);
    }

    public static void saveValidatedPeerBytes(Context context, String trackId, byte[] rawBytes)
            throws IOException {
        saveValidatedPeerBytesIn(directory(context), trackId, rawBytes);
    }

    static void saveValidatedPeerBytesIn(File dir, String trackId, byte[] rawBytes) throws IOException {
        if (rawBytes == null || rawBytes.length == 0 || rawBytes.length > MAX_BYTES) {
            throw new IOException("Invalid romaji size");
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawBytes)).toString();
        } catch (CharacterCodingException badUtf8) {
            throw new IOException("Invalid UTF-8 romaji", badUtf8);
        }
        try {
            JSONObject root = new JSONObject(text);
            if (root.optInt("version", -1) != 1) throw new IOException("Unsupported romaji version");
            JSONObject lines = root.optJSONObject("lines");
            if (lines == null || lines.length() == 0) throw new IOException("Missing romaji lines");
            int valid = 0;
            for (Iterator<String> it = lines.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = lines.opt(k);
                if (!(v instanceof String s) || s.trim().isEmpty()) {
                    throw new IOException("Invalid romaji entry");
                }
                valid++;
            }
            if (valid == 0) throw new IOException("Empty romaji lines");
        } catch (JSONException e) {
            throw new IOException("Invalid romaji JSON", e);
        }
        writeAtomic(dir, trackId, rawBytes);
    }

    public static JSONObject loadLines(Context context, String trackId) {
        return loadLinesIn(directory(context), trackId);
    }

    static JSONObject loadLinesIn(File dir, String trackId) {
        JSONObject root = readJson(dir, trackId);
        if (root.length() == 0) return new JSONObject();
        JSONObject lines = root.optJSONObject("lines");
        if (lines != null) return lines;
        if (!root.has("version") && !root.has("aligned")) return root;
        return new JSONObject();
    }

    public static JSONObject loadAligned(Context context, String trackId) {
        return loadAlignedIn(directory(context), trackId);
    }

    static JSONObject loadAlignedIn(File dir, String trackId) {
        JSONObject root = readJson(dir, trackId);
        JSONObject aligned = root.optJSONObject("aligned");
        return aligned != null ? aligned : new JSONObject();
    }

    public static void delete(Context context, String trackId) {
        deleteIn(directory(context), trackId);
    }

    static void deleteIn(File dir, String trackId) {
        try {
            File file = fileIn(dir, trackId);
            if (file.isFile() && !file.delete()) file.deleteOnExit();
        } catch (IllegalArgumentException ignored) {
        }
    }

    static String serializeCanonical(String source, TreeMap<String, String> sortedLines) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"version\":1,\"source\":");
        appendJsonString(sb, source);
        sb.append(",\"lines\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : sortedLines.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            appendJsonString(sb, entry.getKey());
            sb.append(':');
            appendJsonString(sb, entry.getValue());
        }
        sb.append("}}");
        return sb.toString();
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static void writeAtomic(File dir, String trackId, byte[] bytes) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Cannot create romaji directory");
        }
        File dest = fileIn(dir, trackId);
        File temp = new File(dir, trackId + "." + UUID.randomUUID() + ".part");
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            try {
                Files.move(temp.toPath(), dest.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFallback) {
                Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (temp.isFile()) temp.delete();
        }
    }

    private static JSONObject readJson(File dir, String trackId) {
        final File file;
        try {
            file = fileIn(dir, trackId);
        } catch (IllegalArgumentException invalid) {
            return new JSONObject();
        }
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_BYTES) {
            return new JSONObject();
        }
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int count;
            while ((count = in.read(buf)) != -1) out.write(buf, 0, count);
            return new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
        } catch (IOException | JSONException ignored) {
            return new JSONObject();
        }
    }
}

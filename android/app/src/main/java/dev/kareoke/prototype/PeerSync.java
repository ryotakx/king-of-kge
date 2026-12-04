package dev.kareoke.prototype;

import android.content.Context;
import android.os.StatFs;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One authenticated, sequential sync session. File requests are scoped to its snapshot. */
final class PeerSync {
    private static final int JSON = 1;
    private static final int CHUNK = 2;
    private static final int CONTROL_LIMIT = 256 * 1024;
    private static final int CHUNK_SIZE = 64 * 1024;
    private static final int PAGE_SIZE = 16;
    private static final long MIB = 1024L * 1024;
    private static final int SNAPSHOT_LIMIT = 10_000;

    private record Asset(String sha, long bytes, File file, String lyricsTrackId, long offsetMs) {
        JSONObject descriptor() throws JSONException {
            return new JSONObject().put("sha", sha).put("bytes", bytes);
        }

        void writeFile(DataOutputStream output, long offset) throws IOException {
            try (RandomAccessFile source = new RandomAccessFile(file, "r")) {
                if (source.length() != bytes) throw new IOException("Asset changed");
                source.seek(offset);
                byte[] buffer = new byte[CHUNK_SIZE];
                for (long remaining = bytes - offset; remaining > 0; ) {
                    int count = (int) Math.min(buffer.length, remaining);
                    source.readFully(buffer, 0, count);
                    writeFrame(output, CHUNK, buffer, 0, count);
                    remaining -= count;
                }
            }
        }
    }

    private record Entry(JSONObject track, Asset audio, Asset lyrics, Asset accompaniment, Asset romaji) {
        Asset asset(String kind) {
            return switch (kind) {
                case "audio" -> audio;
                case "lyrics" -> lyrics;
                case "accompaniment" -> accompaniment;
                case "romaji" -> romaji;
                default -> null;
            };
        }
    }

    interface Listener {
        boolean shouldDisconnect();
        void closedByMac();
        boolean takePush();
        void transferring(boolean sending, String title);
        void finished(boolean sending, int count, int skipped, int failed);
        void libraryChanged();
    }

    private final Context context;
    private final LibraryRepository library;
    private List<Entry> snapshot;
    private List<String> exclusions;
    private boolean offered;
    private boolean receiving;

    PeerSync(Context context) {
        this.context = context;
        library = new LibraryRepository(context);
    }

    void run(DataInputStream input, DataOutputStream output, String client, Listener listener) throws Exception {
        try {
            while (true) {
                JSONObject request = readControl(input);
                switch (request.optString("op")) {
                    case "poll" -> {
                        if (listener.shouldDisconnect()) {
                            writeControl(output, status("closed"));
                            return;
                        }
                        if (offered || receiving) { writeControl(output, status("busy")); break; }
                        if (listener.takePush()) {
                            offered = true;
                            loadSnapshot();
                            writeControl(output, status("offered").put("count", snapshot.size()));
                        } else writeControl(output, status("ok"));
                    }
                    case "end-link" -> {
                        writeControl(output, status("ok"));
                        listener.closedByMac();
                        return;
                    }
                    case "begin-send" -> {
                        if (offered || receiving) { writeControl(output, status("busy")); break; }
                        AccompanimentJobs.beginComputerTransfer(context);
                        receiving = true;
                        listener.transferring(false, "");
                        writeControl(output, status("ok"));
                    }
                    case "manifest" -> {
                        if (offered || receiving) manifest(request, output);
                        else writeControl(output, status("not-offered"));
                    }
                    case "push-finished" -> finish(request, output, true, listener);
                    case "end-send" -> finish(request, output, false, listener);
                    case "get" -> {
                        if (offered) download(request, output, listener);
                        else writeControl(output, status("not-offered"));
                    }
                    case "put" -> {
                        if (receiving) upload(request, input, output, client, listener);
                        else writeControl(output, status("not-offered"));
                    }
                    default -> writeControl(output, status("unsupported"));
                }
            }
        } finally {
            if (receiving) AccompanimentJobs.endComputerTransfer(context);
            library.close();
        }
    }

    private void finish(JSONObject request, DataOutputStream output, boolean sending, Listener listener) throws Exception {
        if (sending ? !offered : !receiving) { writeControl(output, status("not-offered")); return; }
        int count = request.optInt("received", -1);
        int skipped = request.optInt("skipped", -1);
        int failed = request.optInt("failed", -1);
        if (count < 0 || skipped < 0 || failed < 0 || (sending && skipped > snapshot.size())) {
            writeControl(output, status("invalid-asset"));
            return;
        }
        if (receiving) AccompanimentJobs.endComputerTransfer(context);
        receiving = false;
        offered = false;
        snapshot = null;
        exclusions = null;
        listener.finished(sending, count, skipped, failed);
        writeControl(output, status("ok"));
    }

    private void manifest(JSONObject request, DataOutputStream output) throws Exception {
        int cursor = request.optInt("cursor", -1);
        if (snapshot == null && cursor == 0) loadSnapshot();
        int limit = snapshot == null ? 0 : Math.max(snapshot.size(), exclusions.size());
        if (snapshot == null || cursor < 0 || cursor > limit) {
            writeControl(output, status("invalid-cursor"));
            return;
        }
        int end = Math.min(limit, cursor + PAGE_SIZE);
        JSONArray items = new JSONArray();
        JSONArray removed = new JSONArray();
        for (int index = cursor; index < end; index++) {
            if (index < snapshot.size()) items.put(snapshot.get(index).track());
            if (index < exclusions.size()) removed.put(exclusions.get(index));
        }
        JSONObject response = status("ok").put("items", items).put("excluded", removed)
                .put("pushProtocol", 1).put("romajiSync", true);
        if (end < limit) response.put("next", end);
        writeControl(output, response);
    }

    private void loadSnapshot() throws Exception {
        snapshot = snapshot();
        exclusions = java.util.Collections.emptyList();
    }

    private List<Entry> snapshot() throws Exception {
        List<TrackEntity> tracks = library.listTracksBlocking();
        if (tracks.size() > SNAPSHOT_LIMIT) throw new IOException("Too many tracks");
        List<Entry> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (TrackEntity track : tracks) {
            File original = library.fileFor(track);
            if (!original.isFile() || original.length() <= 0 || original.length() > 100 * MIB) continue;
            String sha = library.currentFileHash(track);
            String frames = library.currentFlacAudioHash(track);
            String identity = frames.isEmpty() ? sha : "flac:" + frames;
            if (!seen.add(identity)) continue;
            Asset audio = new Asset(sha, original.length(), original, null, 0);
            JSONObject description = new JSONObject()
                    .put("key", identity).put("title", bounded(track.title)).put("artist", bounded(track.artist))
                    .put("format", track.format).put("rate", track.sampleRate)
                    .put("channels", track.channels).put("frames", track.durationFrames)
                    .put("audio", audio.descriptor());
            if (!frames.isEmpty()) description.put("frameHash", frames);

            Asset lyrics = null;
            LyricsEntity current = library.getLyricsBlocking(track.id);
            if (current != null) {
                byte[] bytes = current.rawText.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > 0 && bytes.length <= 2 * MIB) {
                    lyrics = new Asset(digest(bytes), bytes.length, null, track.id, current.offsetMs);
                    description.put("lyrics", lyrics.descriptor().put("offset", current.offsetMs)
                            .put("format", current.format));
                }
            }

            Asset accompaniment = null;
            File backing = LibraryRepository.accompanimentFile(context, track.id);
            if (backing.isFile() && backing.length() > 0 && backing.length() <= 300 * MIB) {
                long size = backing.length();
                accompaniment = new Asset(library.cachedAssetHash(backing, track.id + ".backing"),
                        size, backing, null, 0);
                description.put("accompaniment", accompaniment.descriptor()
                        .put("source", library.accompanimentModel(track)));
            }
            Asset romaji = null;
            File romajiFile = RomajiStore.fileFor(context, track.id);
            if (romajiFile.isFile() && romajiFile.length() > 0 && romajiFile.length() <= RomajiStore.MAX_BYTES) {
                romaji = new Asset(LibraryRepository.sha256(romajiFile), romajiFile.length(), romajiFile, null, 0);
                description.put("romaji", romaji.descriptor());
            }
            result.add(new Entry(description, audio, lyrics, accompaniment, romaji));
        }
        return result;
    }

    private Entry entry(String key) {
        return snapshot == null ? null : snapshot.stream().filter(candidate -> key.equals(candidate.track().optString("key")))
                .findFirst().orElse(null);
    }

    private void download(JSONObject request, DataOutputStream output, Listener listener)
            throws Exception {
        String key = request.optString("key");
        String kind = request.optString("kind");
        String sha = request.optString("sha");
        long offset = request.optLong("offset", -1);
        Entry entry = entry(key);
        Asset asset = entry == null ? null : entry.asset(kind);
        if (asset == null || offset < 0 || offset > asset.bytes() || !sha.equals(asset.sha())) {
            writeControl(output, status("asset-changed"));
            return;
        }
        if (asset.file() != null && (!asset.file().isFile() || asset.file().length() != asset.bytes())) {
            writeControl(output, status("asset-changed"));
            return;
        }
        byte[] lyrics = null;
        if (asset.lyricsTrackId() != null) {
            LyricsEntity current = library.getLyricsBlocking(asset.lyricsTrackId());
            if (current != null) lyrics = current.rawText.getBytes(StandardCharsets.UTF_8);
            if (lyrics == null || current.offsetMs != asset.offsetMs() ||
                    lyrics.length != asset.bytes() || !digest(lyrics).equals(sha)) {
                writeControl(output, status("asset-changed"));
                return;
            }
        }
        listener.transferring(true, entry.track().optString("title"));
        writeControl(output, status("ready").put("bytes", asset.bytes()).put("offset", offset));
        if (lyrics == null) {
            asset.writeFile(output, offset);
        } else {
            for (int index = (int) offset; index < lyrics.length; ) {
                int count = Math.min(CHUNK_SIZE, lyrics.length - index);
                writeFrame(output, CHUNK, lyrics, index, count);
                index += count;
            }
        }
    }

    private record Upload(String key, String kind, String sha, long bytes, long offsetMs,
                          LibraryRepository.PeerAudio source) {
        static Upload read(JSONObject request) throws JSONException {
            JSONObject track = request.getJSONObject("track");
            String kind = request.getString("kind");
            long max = switch (kind) {
                case "audio" -> 100 * MIB;
                case "lyrics" -> 2 * MIB;
                case "accompaniment" -> 300 * MIB;
                case "romaji" -> RomajiStore.MAX_BYTES;
                default -> 0;
            };
            if (max == 0) throw new JSONException("Unsupported upload kind");
            JSONObject asset = track.getJSONObject(kind);
            String sha = asset.getString("sha");
            long bytes = asset.getLong("bytes");
            String format = track.getString("format");
            String originalSha = track.getJSONObject("audio").getString("sha");
            String key = track.getString("key");
            String frame = track.optString("frameHash");
            String title = track.getString("title");
            String artist = track.getString("artist");
            long offsetMs = asset.optLong("offset", 0);
            boolean keyMatches = "flac".equals(format) ? isHash(frame) && key.equals("flac:" + frame) :
                    frame.isEmpty() && key.equals(originalSha);
            if (!(keyMatches && isHash(sha) && isHash(originalSha) && bytes > 0 && bytes <= max &&
                    allowedFormat(format) &&
                    offsetMs >= -30_000 && offsetMs <= 30_000 &&
                    bounded(title).equals(title) && bounded(artist).equals(artist))) {
                throw new JSONException("Invalid upload asset");
            }
            return new Upload(key, kind, sha, bytes, offsetMs,
                    new LibraryRepository.PeerAudio(key, originalSha, format, title, artist));
        }

        private static boolean isHash(String text) { return text.matches("[a-f0-9]{64}"); }

        private static boolean allowedFormat(String format) {
            return switch (format) {
                case "flac", "wav", "mp3", "m4a", "aac" -> true;
                default -> false;
            };
        }
    }

    private void upload(JSONObject request, DataInputStream input, DataOutputStream output, String client,
                        Listener listener) throws Exception {
        final Upload item;
        try { item = Upload.read(request); }
        catch (JSONException invalid) { writeControl(output, status("invalid-asset")); return; }

        TrackEntity track = library.findPeerTrack(item.source().sha(), item.key());
        if (track == null && !"audio".equals(item.kind())) { writeControl(output, status("audio-missing")); return; }
        if (track != null) {
            boolean present = switch (item.kind()) {
                case "audio" -> true;
                case "lyrics" -> library.getLyricsBlocking(track.id) != null;
                case "accompaniment" -> LibraryRepository.accompanimentFile(context, track.id).isFile();
                case "romaji" -> RomajiStore.exists(context, track.id);
                default -> false;
            };
            if (present) { writeControl(output, status("exists")); return; }
        }

        File partial = stage(client, item);
        if (partial == null) { writeControl(output, status("no-space")); return; }
        listener.transferring(false, item.source().title());
        try (RandomAccessFile outputFile = new RandomAccessFile(partial, "rw")) {
            if (outputFile.length() > item.bytes()) outputFile.setLength(0);
            long offset = outputFile.length();
            outputFile.seek(offset);
            writeControl(output, status("ready").put("bytes", item.bytes()).put("offset", offset));
            byte[] buffer = new byte[CHUNK_SIZE];
            while (offset < item.bytes()) {
                int type = input.readUnsignedByte();
                int size = input.readInt();
                if (type != CHUNK || size <= 0 || size > buffer.length || size > item.bytes() - offset) {
                    throw new IOException("Invalid asset chunk");
                }
                input.readFully(buffer, 0, size);
                outputFile.write(buffer, 0, size);
                offset += size;
            }
            outputFile.getFD().sync();
        }

        try {
            if (!LibraryRepository.sha256(partial).equals(item.sha())) {
                writeControl(output, status("checksum"));
                return;
            }
            switch (item.kind()) {
                case "audio" -> library.importPeerAudioBlocking(partial, item.source());
                case "lyrics" -> {
                    String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(
                            Files.readAllBytes(partial.toPath()))).toString();
                    library.importPeerLyricsBlocking(track, text, item.offsetMs());
                }
                case "accompaniment" -> library.importPeerAccompanimentBlocking(track, partial);
                case "romaji" -> library.importPeerRomajiBlocking(track, partial);
                default -> throw new IllegalStateException("Unknown asset");
            }
            listener.libraryChanged();
            writeControl(output, status("saved"));
        } catch (Exception rejected) {
            writeControl(output, status("commit-rejected"));
        } finally {
            Files.deleteIfExists(partial.toPath());
        }
    }

    private File stage(String client, Upload item) throws Exception {
        File folder = new File(context.getFilesDir(), "peer-staging");
        if (!folder.isDirectory() && !folder.mkdirs()) return null;
        String name = digest((client + "/" + item.key() + "/" + item.kind() + "/" + item.sha())
                .getBytes(StandardCharsets.UTF_8));
        File partial = new File(folder, name + ".part");
        File[] files = folder.listFiles();
        if (files == null) return null;
        long cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
        long used = 0;
        for (File file : files) {
            if (file.lastModified() < cutoff && file.delete()) continue;
            used += file.length();
        }
        long existing = Math.min(partial.length(), item.bytes());
        long free = new StatFs(folder.getAbsolutePath()).getAvailableBytes();
        if (used + item.bytes() - existing > 1024 * MIB || free < item.bytes() * 2 - existing) return null;
        return partial;
    }

    private static String bounded(String text) {
        if (text == null) return "";
        return text.substring(0, text.offsetByCodePoints(0, Math.min(256, text.codePointCount(0, text.length()))));
    }

    private static JSONObject status(String value) throws JSONException { return new JSONObject().put("status", value); }

    private static String digest(byte[] bytes) throws Exception {
        return LibraryRepository.toHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static JSONObject readControl(DataInputStream input) throws Exception {
        int type = input.readUnsignedByte();
        int count = input.readInt();
        if (type != JSON || count <= 0 || count > CONTROL_LIMIT) throw new IOException("Invalid sync frame");
        byte[] frame = new byte[count];
        input.readFully(frame);
        return new JSONObject(new String(frame, StandardCharsets.UTF_8));
    }

    private static void writeControl(DataOutputStream output, JSONObject json) throws IOException {
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > CONTROL_LIMIT) throw new IOException("Sync control frame exceeds limit");
        writeFrame(output, JSON, bytes, 0, bytes.length);
    }

    private static void writeFrame(DataOutputStream output, int type, byte[] data, int start, int count)
            throws IOException {
        output.writeByte(type);
        output.writeInt(count);
        output.write(data, start, count);
        output.flush();
    }
}

package dev.kareoke.prototype;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Persistent on-demand separation model store (Android uses single HT-Demucs model),
 * atomic SHA-256 verified installation, v1.6.0 codeCacheDir migration, and
 * cross-process accompaniment failure markers.
 */
final class AccompanimentModelStore {
    static final String HT_DEMUCS_ID = "ht-demucs";
    static final String KIM_ID = "mel-band-roformer-kim";
    static final String HT_RELEASE_TAG = "models-v1";
    static final String HT_ASSET_NAME = "ht-demucs-unified-v1.onnx";
    static final String HT_DOWNLOAD_URL =
            "https://github.com/ryotakx/king-of-kge/releases/download/" + HT_RELEASE_TAG + "/" + HT_ASSET_NAME;
    static final String HT_SHA256_SUMS_URL =
            "https://github.com/ryotakx/king-of-kge/releases/download/" + HT_RELEASE_TAG + "/SHA256SUMS.txt";
    static final String HT_EXPECTED_SHA256 =
            "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a";
    static final long HT_APPROX_BYTES = 165_612_636L;
    static final long HT_MAX_BYTES = 400L * 1024L * 1024L;

    private static final String TAG = "KareokeModelStore";
    private static final String LEGACY_V2_FILE = "htdemucs-v2.onnx";
    private static final String LEGACY_V1_FILE = "htdemucs-v1.onnx";
    private static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;

    interface DownloadCallback {
        void onProgress(long bytesWritten, long totalBytes);
        void onVerifying();
        void onReady(File modelFile);
        void onCancelled();
        void onError(String message);
    }

    private AccompanimentModelStore() {}

    static String canonicalModelId(String raw) {
        if (raw == null) return HT_DEMUCS_ID;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || "ht-demucs".equals(lower) || "htdemucs".equals(lower)
                || "htdemucs-v1".equals(lower) || "htdemucs-v2".equals(lower)
                || "ht".equals(lower) || lower.contains("demucs")) {
            return HT_DEMUCS_ID;
        }
        if ("mel-band-roformer-kim".equals(lower) || "kim".equals(lower) || lower.contains("roformer")) {
            return KIM_ID;
        }
        return lower;
    }

    static File modelsDir(File filesDir) {
        return new File(filesDir, "models");
    }

    static File modelsDir(Context context) {
        return modelsDir(context.getFilesDir());
    }

    static File modelFile(File filesDir) {
        return new File(modelsDir(filesDir), HT_ASSET_NAME);
    }

    static File modelFile(Context context) {
        return modelFile(context.getFilesDir());
    }

    static boolean hasReadyModel(Context context) {
        File target = modelFile(context);
        return target.isFile() && target.length() > 0;
    }

    static File readyModelFile(Context context) {
        File target = modelFile(context);
        return (target.isFile() && target.length() > 0) ? target : null;
    }

    static long readyModelBytes(Context context) {
        File target = modelFile(context);
        return (target.isFile() && target.length() > 0) ? target.length() : 0L;
    }

    static boolean deleteModel(Context context) {
        File target = modelFile(context);
        File part = new File(target.getPath() + ".part");
        boolean deleted = !target.exists() || target.delete();
        if (part.exists()) part.delete();
        return deleted;
    }

    static boolean migrateLegacyIfPresent(Context context) {
        return migrateLegacyIfPresent(context.getFilesDir(), context.getCodeCacheDir(), HT_EXPECTED_SHA256);
    }

    /**
     * Migrates v1.6.0 codeCacheDir/htdemucs-v2.onnx into persistent filesDir/models/
     * if verified, preventing forced re-download on overwrite upgrade.
     */
    static boolean migrateLegacyIfPresent(File filesDir, File codeCacheDir, String expectedSha256) {
        File target = modelFile(filesDir);
        if (target.isFile() && target.length() > 0) {
            cleanupLegacyFiles(codeCacheDir);
            return true;
        }
        if (codeCacheDir == null || !codeCacheDir.isDirectory()) return false;
        File legacy = new File(codeCacheDir, LEGACY_V2_FILE);
        if (!legacy.isFile() || legacy.length() <= 0) {
            return false;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            return false;
        }
        File staging = new File(target.getPath() + ".part");
        try {
            String actual = sha256Hex(legacy);
            if (!isValidSha256Hex(expectedSha256)
                    || !MessageDigest.isEqual(
                            expectedSha256.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                            actual.getBytes(StandardCharsets.US_ASCII))) {
                warn("legacy cached model checksum mismatch; skipping migration", null);
                return false;
            }
            Files.copy(legacy.toPath(), staging.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (!installVerifiedPart(staging, target, expectedSha256)) {
                return false;
            }
            cleanupLegacyFiles(codeCacheDir);
            return true;
        } catch (Exception error) {
            warn("legacy model migration failed", error);
            if (staging.exists()) staging.delete();
            return false;
        }
    }

    private static void warn(String message, Throwable error) {
        try {
            if (error == null) Log.w(TAG, message);
            else Log.w(TAG, message, error);
        } catch (RuntimeException | LinkageError ignored) {
            // Safe fallback in local JVM unit tests where android.util.Log is stubbed.
        }
    }

    private static void cleanupLegacyFiles(File codeCacheDir) {
        if (codeCacheDir == null) return;
        new File(codeCacheDir, LEGACY_V2_FILE).delete();
        new File(codeCacheDir, "htdemucs-v2.part").delete();
        new File(codeCacheDir, LEGACY_V1_FILE).delete();
        new File(codeCacheDir, "htdemucs-v1.part").delete();
    }

    /**
     * Verifies {@code partFile} against {@code expectedSha256} and atomically promotes it to
     * {@code destination}. Deletes {@code partFile} on mismatch without touching {@code destination}.
     */
    static boolean installVerifiedPart(File partFile, File destination, String expectedSha256) throws IOException {
        if (partFile == null || !partFile.isFile() || destination == null) return false;
        if (!isValidSha256Hex(expectedSha256)) {
            partFile.delete();
            return false;
        }
        String actual = sha256Hex(partFile);
        if (!MessageDigest.isEqual(
                expectedSha256.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII))) {
            partFile.delete();
            return false;
        }
        File parent = destination.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Cannot create persistent models directory");
        }
        atomicMove(partFile, destination);
        return true;
    }

    static String sha256Hex(File file) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                sha256.update(buf, 0, n);
            }
            return toHex(sha256.digest());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    static AtomicBoolean downloadModel(Context context, DownloadCallback callback) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Handler main = new Handler(Looper.getMainLooper());
        Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            Context lctx = LocaleUtil.localized(app);
            File dir = modelsDir(app);
            File destFile = modelFile(app);
            File partFile = new File(destFile.getPath() + ".part");
            try {
                if (!AppUpdater.isTrustedGithubUrl(HT_DOWNLOAD_URL)
                        || !AppUpdater.isTrustedGithubUrl(HT_SHA256_SUMS_URL)) {
                    throw new IOException(lctx.getString(R.string.model_err_untrusted_url));
                }
                if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                    throw new IOException(lctx.getString(R.string.model_err_storage));
                }
                if (partFile.exists()) partFile.delete();

                HttpURLConnection conn = openTrustedHttps(HT_DOWNLOAD_URL);
                MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                try {
                    int status = conn.getResponseCode();
                    if (status < 200 || status >= 300) {
                        throw new IOException(lctx.getString(R.string.update_err_http, status));
                    }
                    long contentLength = conn.getContentLengthLong();
                    long total = contentLength > 0 ? contentLength : HT_APPROX_BYTES;
                    try (InputStream in = new BufferedInputStream(conn.getInputStream());
                         FileOutputStream out = new FileOutputStream(partFile)) {
                        byte[] buf = new byte[64 * 1024];
                        long written = 0;
                        long lastNotify = 0;
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                                partFile.delete();
                                main.post(callback::onCancelled);
                                return;
                            }
                            out.write(buf, 0, read);
                            sha256.update(buf, 0, read);
                            written += read;
                            if (written > HT_MAX_BYTES) {
                                throw new IOException(lctx.getString(R.string.model_err_too_large));
                            }
                            long now = SystemClock.elapsedRealtime();
                            if (now - lastNotify >= 120 || (total > 0 && written >= total)) {
                                lastNotify = now;
                                final long w = written;
                                final long t = total;
                                main.post(() -> callback.onProgress(w, t));
                            }
                        }
                        out.getFD().sync();
                    }
                } finally {
                    conn.disconnect();
                }

                if (cancelled.get()) {
                    partFile.delete();
                    main.post(callback::onCancelled);
                    return;
                }

                main.post(callback::onVerifying);
                String expected = resolveExpectedSha256();
                String actual = toHex(sha256.digest());
                if (!isValidSha256Hex(expected)
                        || !MessageDigest.isEqual(
                                expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                                actual.getBytes(StandardCharsets.US_ASCII))) {
                    partFile.delete();
                    String msg = lctx.getString(R.string.model_err_checksum);
                    main.post(() -> callback.onError(msg));
                    return;
                }
                atomicMove(partFile, destFile);
                main.post(() -> callback.onReady(destFile));
            } catch (Exception e) {
                if (partFile.exists()) partFile.delete();
                if (cancelled.get()) {
                    main.post(callback::onCancelled);
                    return;
                }
                String msg = e.getMessage();
                String fallback = (msg == null || msg.trim().isEmpty())
                        ? lctx.getString(R.string.model_err_network)
                        : msg;
                main.post(() -> callback.onError(fallback));
            }
        }, "kareoke-model-download");
        worker.setDaemon(true);
        worker.start();
        return cancelled;
    }

    private static String resolveExpectedSha256() throws IOException {
        if (isValidSha256Hex(HT_EXPECTED_SHA256)) {
            return HT_EXPECTED_SHA256.toLowerCase(Locale.ROOT);
        }
        HttpURLConnection shaConn = openTrustedHttps(HT_SHA256_SUMS_URL);
        try {
            if (shaConn.getResponseCode() >= 200 && shaConn.getResponseCode() < 300) {
                String sums = readUtf8(shaConn.getInputStream());
                return AppUpdater.parseSha256Sum(sums, HT_ASSET_NAME);
            }
            return null;
        } finally {
            shaConn.disconnect();
        }
    }

    private static HttpURLConnection openTrustedHttps(String initialUrl) throws IOException {
        String current = initialUrl;
        for (int hops = 0; hops < 6; hops++) {
            if (!AppUpdater.isTrustedGithubUrl(current)) {
                throw new IOException("Untrusted model URL");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "KingOfKge/" + BuildConfig.VERSION_NAME);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("Empty redirect location");
                }
                current = new URL(new URL(current), location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String readUtf8(InputStream in) throws IOException {
        try (InputStream stream = new BufferedInputStream(in);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = stream.read(buf)) != -1) {
                total += n;
                if (total > MAX_TEXT_BYTES) throw new IOException("Response too large");
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static void atomicMove(File source, File destination) throws IOException {
        try {
            Files.move(source.toPath(), destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean isValidSha256Hex(String value) {
        return value != null && value.trim().toLowerCase(Locale.ROOT).matches("[0-9a-f]{64}");
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    // --- Cross-process accompaniment failure markers ---

    private static File failuresDir(File filesDir) {
        return new File(filesDir, "accompaniment-failures");
    }

    private static String failureFileName(String trackId) {
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(trackId.getBytes(StandardCharsets.UTF_8));
        return encoded + ".err";
    }

    static void markTrackFailed(Context context, String trackId, String reason) {
        if (context == null || trackId == null || trackId.isBlank()) return;
        File dir = failuresDir(context.getFilesDir());
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return;
        File target = new File(dir, failureFileName(trackId));
        File part = new File(target.getPath() + ".part");
        String payload = trackId + "\n" + (reason == null ? "" : reason.replace('\n', ' '));
        try {
            Files.write(part.toPath(), payload.getBytes(StandardCharsets.UTF_8));
            atomicMove(part, target);
        } catch (IOException ignored) {
            if (part.exists()) part.delete();
        }
    }

    static void clearTrackFailed(Context context, String trackId) {
        if (context == null || trackId == null || trackId.isBlank()) return;
        File target = new File(failuresDir(context.getFilesDir()), failureFileName(trackId));
        if (target.isFile()) target.delete();
    }

    static void clearAllTrackFailures(Context context) {
        if (context == null) return;
        File dir = failuresDir(context.getFilesDir());
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) f.delete();
        }
    }

    static boolean isTrackFailed(Context context, String trackId) {
        if (context == null || trackId == null || trackId.isBlank()) return false;
        return new File(failuresDir(context.getFilesDir()), failureFileName(trackId)).isFile();
    }

    static Set<String> failedTrackIds(Context context) {
        Set<String> result = new HashSet<>();
        if (context == null) return result;
        File dir = failuresDir(context.getFilesDir());
        File[] files = dir.listFiles((d, name) -> name.endsWith(".err"));
        if (files == null) return result;
        for (File file : files) {
            try {
                String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                int nl = content.indexOf('\n');
                String id = (nl >= 0 ? content.substring(0, nl) : content).trim();
                if (!id.isEmpty()) result.add(id);
            } catch (IOException ignored) { }
        }
        return result;
    }
}

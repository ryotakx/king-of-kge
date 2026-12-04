package dev.kareoke.prototype;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Manual GitHub Releases update checker and verified APK downloader/installer. */
final class AppUpdater {
    static final String LATEST_RELEASE_URL = "https://api.github.com/repos/ryotakx/king-of-kge/releases/latest";
    static final String FALLBACK_RELEASE_PAGE = "https://github.com/ryotakx/king-of-kge/releases";

    record ReleaseInfo(
            String version,
            String tag,
            String notes,
            String htmlUrl,
            String assetName,
            String assetUrl,
            long assetSize,
            String sha256Url) {}

    interface CheckCallback {
        void onUpToDate(String currentVersion);
        void onUpdateAvailable(ReleaseInfo info);
        void onError(String message);
    }

    interface DownloadCallback {
        void onProgress(long bytesWritten, long totalBytes);
        void onVerifying();
        void onReady(File apkFile);
        void onCancelled();
        void onError(String message);
    }

    private AppUpdater() {}

    static boolean isNewerVersion(String remote, String current) {
        int[] r = parseVersionParts(remote);
        int[] c = parseVersionParts(current);
        int count = Math.max(r.length, c.length);
        for (int i = 0; i < count; i++) {
            int rv = i < r.length ? r[i] : 0;
            int cv = i < c.length ? c[i] : 0;
            if (rv != cv) return rv > cv;
        }
        return false;
    }

    private static int[] parseVersionParts(String raw) {
        if (raw == null) return new int[0];
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        int plus = s.indexOf('+');
        int cut = dash >= 0 && plus >= 0 ? Math.min(dash, plus) : Math.max(dash, plus);
        if (cut >= 0) s = s.substring(0, cut);
        if (s.isEmpty()) return new int[0];
        String[] tokens = s.split("\\.");
        int[] out = new int[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            try {
                out[i] = Integer.parseInt(tokens[i]);
            } catch (NumberFormatException ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    static String parseSha256Sum(String content, String fileName) {
        if (content == null || fileName == null || fileName.isEmpty()) return null;
        String targetBase = new File(fileName).getName();
        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\s+", 2);
            if (parts.length != 2) continue;
            String digest = parts[0].toLowerCase(Locale.ROOT);
            String file = parts[1].trim();
            if (file.startsWith("*")) file = file.substring(1);
            String base = new File(file).getName();
            if ((file.equals(targetBase) || base.equals(targetBase)) && digest.matches("[0-9a-f]{64}")) {
                return digest;
            }
        }
        return null;
    }

    static ReleaseInfo parseReleaseJson(String rawJson) throws JSONException {
        JSONObject obj = new JSONObject(rawJson);
        String tag = obj.getString("tag_name");
        String version = (tag.startsWith("v") || tag.startsWith("V")) ? tag.substring(1) : tag;
        String notes = obj.optString("body", "").trim();
        String htmlUrl = obj.optString("html_url", "");
        if (!htmlUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
            htmlUrl = FALLBACK_RELEASE_PAGE;
        }

        String apkName = null;
        String apkUrl = null;
        long apkSize = 0;
        String shaUrl = null;

        JSONArray assets = obj.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                String url = asset.optString("browser_download_url", "");
                if (!url.toLowerCase(Locale.ROOT).startsWith("https://")) continue;
                if ("SHA256SUMS.txt".equals(name)) {
                    shaUrl = url;
                } else if (name.toLowerCase(Locale.ROOT).endsWith(".apk")
                        && (apkUrl == null || name.toLowerCase(Locale.ROOT).contains("android"))) {
                    apkName = name;
                    apkUrl = url;
                    apkSize = asset.optLong("size", 0L);
                }
            }
        }
        return new ReleaseInfo(version, tag, notes, htmlUrl, apkName, apkUrl, apkSize, shaUrl);
    }

    static void checkLatest(Context context, CheckCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            Context lctx = LocaleUtil.localized(app);
            try {
                HttpURLConnection conn = openHttps(LATEST_RELEASE_URL, true);
                try {
                    int status = conn.getResponseCode();
                    if (status == 404) {
                        main.post(() -> callback.onUpToDate(BuildConfig.VERSION_NAME));
                        return;
                    }
                    if (status < 200 || status >= 300) {
                        String msg = lctx.getString(R.string.update_err_http, status);
                        main.post(() -> callback.onError(msg));
                        return;
                    }
                    String body = readUtf8(conn.getInputStream());
                    ReleaseInfo info = parseReleaseJson(body);
                    if (isNewerVersion(info.version(), BuildConfig.VERSION_NAME)) {
                        main.post(() -> callback.onUpdateAvailable(info));
                    } else {
                        main.post(() -> callback.onUpToDate(BuildConfig.VERSION_NAME));
                    }
                } finally {
                    conn.disconnect();
                }
            } catch (Exception e) {
                String msg = e.getMessage();
                String fallback = (msg == null || msg.trim().isEmpty())
                        ? lctx.getString(R.string.update_err_network)
                        : msg;
                main.post(() -> callback.onError(fallback));
            }
        }, "kareoke-update-check");
        worker.setDaemon(true);
        worker.start();
    }

    static AtomicBoolean downloadAndVerify(Context context, ReleaseInfo info, DownloadCallback callback) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Handler main = new Handler(Looper.getMainLooper());
        Context app = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            Context lctx = LocaleUtil.localized(app);
            File partFile = null;
            try {
                if (info.assetUrl() == null || info.assetName() == null
                        || !info.assetUrl().toLowerCase(Locale.ROOT).startsWith("https://")) {
                    throw new IOException(lctx.getString(R.string.update_err_network));
                }
                File updatesDir = new File(app.getCacheDir(), "updates");
                if (!updatesDir.exists() && !updatesDir.mkdirs()) {
                    throw new IOException("Cannot prepare updates cache directory");
                }
                File[] existing = updatesDir.listFiles();
                if (existing != null) {
                    for (File item : existing) item.delete();
                }

                String safeName = new File(info.assetName()).getName();
                partFile = new File(updatesDir, safeName + ".part");
                File destFile = new File(updatesDir, safeName);

                HttpURLConnection conn = openHttps(info.assetUrl(), false);
                MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                try {
                    int status = conn.getResponseCode();
                    if (status < 200 || status >= 300) {
                        throw new IOException(lctx.getString(R.string.update_err_http, status));
                    }
                    long total = conn.getContentLengthLong() > 0 ? conn.getContentLengthLong() : info.assetSize();
                    try (InputStream in = new BufferedInputStream(conn.getInputStream());
                         FileOutputStream out = new FileOutputStream(partFile)) {
                        byte[] buf = new byte[64 * 1024];
                        long written = 0;
                        long lastNotify = 0;
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                                if (partFile.exists()) partFile.delete();
                                main.post(callback::onCancelled);
                                return;
                            }
                            out.write(buf, 0, read);
                            sha256.update(buf, 0, read);
                            written += read;
                            long now = android.os.SystemClock.elapsedRealtime();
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
                    if (partFile.exists()) partFile.delete();
                    main.post(callback::onCancelled);
                    return;
                }

                if (info.sha256Url() != null && info.sha256Url().toLowerCase(Locale.ROOT).startsWith("https://")) {
                    main.post(callback::onVerifying);
                    HttpURLConnection shaConn = openHttps(info.sha256Url(), false);
                    try {
                        if (shaConn.getResponseCode() >= 200 && shaConn.getResponseCode() < 300) {
                            String sums = readUtf8(shaConn.getInputStream());
                            String expected = parseSha256Sum(sums, safeName);
                            if (expected != null) {
                                String actual = toHex(sha256.digest());
                                if (!expected.equals(actual)) {
                                    if (partFile.exists()) partFile.delete();
                                    String msg = lctx.getString(R.string.update_err_checksum);
                                    main.post(() -> callback.onError(msg));
                                    return;
                                }
                            }
                        }
                    } finally {
                        shaConn.disconnect();
                    }
                }

                if (destFile.exists()) destFile.delete();
                if (!partFile.renameTo(destFile)) {
                    throw new IOException("Cannot finalize downloaded APK");
                }
                main.post(() -> callback.onReady(destFile));
            } catch (Exception e) {
                if (partFile != null && partFile.exists()) partFile.delete();
                if (cancelled.get()) {
                    main.post(callback::onCancelled);
                    return;
                }
                String msg = e.getMessage();
                String fallback = (msg == null || msg.trim().isEmpty())
                        ? lctx.getString(R.string.update_err_network)
                        : msg;
                main.post(() -> callback.onError(fallback));
            }
        }, "kareoke-update-download");
        worker.setDaemon(true);
        worker.start();
        return cancelled;
    }

    static boolean installApk(Activity activity, File apkFile) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(perm);
            return false;
        }
        Uri contentUri = FileProvider.getUriForFile(
                activity, BuildConfig.APPLICATION_ID + ".fileprovider", apkFile);
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(contentUri, "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(install);
        return true;
    }

    private static HttpURLConnection openHttps(String initialUrl, boolean githubApi) throws IOException {
        String current = initialUrl;
        for (int hops = 0; hops < 6; hops++) {
            if (!current.toLowerCase(Locale.ROOT).startsWith("https://")) {
                throw new IOException("HTTPS required");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(30_000);
            conn.setRequestProperty("User-Agent", "KingOfKge/" + BuildConfig.VERSION_NAME);
            if (githubApi) {
                conn.setRequestProperty("Accept", "application/vnd.github+json");
            }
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
            int n;
            while ((n = stream.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }
}

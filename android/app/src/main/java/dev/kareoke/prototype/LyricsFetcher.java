package dev.kareoke.prototype;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Lightweight dual-source lyrics (LRCLIB + NetEase) and Japanese romaji (NetEase romalrc) client.
 */
public final class LyricsFetcher {
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final String LRCLIB_BASE = "https://lrclib.net/api";
    private static final String NETEASE_SEARCH = "https://music.163.com/api/search/get/web";
    private static final String NETEASE_LYRIC = "https://music.163.com/api/song/lyric";

    private static final Pattern UNSEARCHABLE_TITLE = Pattern.compile(
            "^(?:track|audio|recording|song|untitled)[\\s_-]*\\d*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PARENTHETICAL_SUFFIX = Pattern.compile(
            "\\s*[\\[(（【](?:remaster(?:ed)?|feat\\.?[^\\])）】]*|ft\\.?[^\\])）】]*|ver\\.?[^\\])）】]*|explicit|clean|deluxe|bonus)[\\])）】]\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern VERSION_SPLIT = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Set<String> VERSION_TAGS = new HashSet<>(Arrays.asList(
            "live", "现场", "現場", "cover", "翻唱", "instrumental", "伴奏", "offvocal", "karaoke", "remix", "dj", "acoustic"
    ));

    public static final class FetchLyricsResult {
        public final String lyricsText;
        public final String source;
        public final boolean isSynced;
        public final String neteaseLrc;
        public final String neteaseRomalrc;
        public final boolean networkOrRateLimitError;

        FetchLyricsResult(String lyricsText, String source, boolean isSynced,
                          String neteaseLrc, String neteaseRomalrc,
                          boolean networkOrRateLimitError) {
            this.lyricsText = lyricsText;
            this.source = source;
            this.isSynced = isSynced;
            this.neteaseLrc = neteaseLrc;
            this.neteaseRomalrc = neteaseRomalrc;
            this.networkOrRateLimitError = networkOrRateLimitError;
        }
    }

    public static final class FetchRomajiResult {
        public final Map<String, String> lines;
        public final boolean networkOrRateLimitError;

        FetchRomajiResult(Map<String, String> lines, boolean networkOrRateLimitError) {
            this.lines = lines;
            this.networkOrRateLimitError = networkOrRateLimitError;
        }
    }

    private static final class ScoredCandidate {
        final double score;
        final JSONObject payload;

        ScoredCandidate(double score, JSONObject payload) {
            this.score = score;
            this.payload = payload;
        }
    }

    private static final class HttpReply {
        final int status;
        final String body;
        final boolean transportError;

        HttpReply(int status, String body, boolean transportError) {
            this.status = status;
            this.body = body;
            this.transportError = transportError;
        }

        boolean isBlockedOrServerError() {
            return transportError || status == 403 || status == 406 || status == 429 || status >= 500;
        }
    }

    private LyricsFetcher() {}

    public static boolean isSearchableTitle(String title) {
        if (title == null) return false;
        String clean = Normalizer.normalize(title, Normalizer.Form.NFKC).trim();
        if (clean.isEmpty()) return false;
        if (UNSEARCHABLE_TITLE.matcher(clean).matches()) return false;
        boolean hasLetter = false;
        for (int i = 0; i < clean.length(); ) {
            int cp = clean.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetter(cp)) {
                hasLetter = true;
                break;
            }
        }
        return hasLetter;
    }

    public static String normalizeForMatch(String text) {
        if (text == null) return "";
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
        nfkc = nfkc.replace('（', '(').replace('）', ')').replace('【', '[').replace('】', ']');
        String stripped = PARENTHETICAL_SUFFIX.matcher(nfkc).replaceAll("").trim();
        if (stripped.isEmpty()) stripped = nfkc;
        return stripped.replaceAll("\\s+", " ");
    }

    public static Set<String> extractVersionTags(String text) {
        Set<String> tags = new HashSet<>();
        if (text == null || text.isBlank()) return tags;
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String compact = nfkc.replaceAll("\\s+", "");
        if (compact.contains("offvocal")) tags.add("offvocal");
        for (String token : VERSION_SPLIT.split(nfkc)) {
            if (!token.isEmpty() && VERSION_TAGS.contains(token)) {
                tags.add(token);
            }
        }
        for (String tag : Arrays.asList("现场", "現場", "翻唱", "伴奏")) {
            if (nfkc.contains(tag)) tags.add(tag);
        }
        return tags;
    }

    public static List<String> artistTokens(String artist) {
        List<String> tokens = new ArrayList<>();
        if (artist == null || artist.isBlank()) return tokens;
        String nfkc = Normalizer.normalize(artist, Normalizer.Form.NFKC).trim();
        for (String part : nfkc.split("(?i)[/,、&;]|\\bfeat\\.?\\b|\\bft\\.?\\b")) {
            String clean = part.trim().toLowerCase(Locale.ROOT);
            if (!clean.isEmpty()) tokens.add(clean);
        }
        return tokens;
    }

    /**
     * Returns >= 0 match score if candidate passes duration, version-tag, title, and artist gates; < 0 otherwise.
     */
    public static double scoreCandidate(String localTitle, String localArtist, double localDurationSec,
                                        String candTitle, String candArtist, double candDurationSec) {
        if (candTitle == null || candTitle.isBlank()) return -1.0;

        if (localDurationSec > 0 && candDurationSec > 0) {
            double tolerance = Math.max(5.0, localDurationSec * 0.04);
            if (Math.abs(candDurationSec - localDurationSec) > tolerance) return -1.0;
        }

        Set<String> localVersions = extractVersionTags(localTitle);
        Set<String> candVersions = extractVersionTags(candTitle);
        for (String tag : candVersions) {
            if (!localVersions.contains(tag)) return -1.0;
        }

        String normLocal = normalizeForMatch(localTitle);
        String normCand = normalizeForMatch(candTitle);
        String compactLocal = compactAlnum(normLocal);
        String compactCand = compactAlnum(normCand);
        if (compactLocal.isEmpty() || compactCand.isEmpty()) return -1.0;

        double titleScore;
        if (compactLocal.equals(compactCand)) {
            titleScore = 100.0;
        } else if (Math.min(compactLocal.length(), compactCand.length()) >= 2
                && (compactCand.contains(compactLocal) || compactLocal.contains(compactCand))) {
            titleScore = 82.0;
        } else {
            double sim = similarity(compactLocal, compactCand);
            if (sim < 0.72) return -1.0;
            titleScore = sim * 80.0;
        }

        List<String> localArtists = artistTokens(localArtist);
        if (!localArtists.isEmpty()) {
            String compactCandArtist = compactAlnum(candArtist == null ? "" : candArtist);
            if (compactCandArtist.isEmpty()) return -1.0;
            boolean matched = false;
            for (String token : localArtists) {
                String compactToken = compactAlnum(token);
                if (compactToken.isEmpty()) continue;
                if (compactCandArtist.contains(compactToken) || compactToken.contains(compactCandArtist)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) return -1.0;
            titleScore += 20.0;
        }

        if (localDurationSec > 0 && candDurationSec > 0) {
            titleScore -= Math.abs(candDurationSec - localDurationSec) * 0.5;
        }
        return titleScore;
    }

    public static boolean isValidLyricsContent(String rawLyrics) {
        if (rawLyrics == null || rawLyrics.isBlank()) return false;
        String normalized = PeerLyrics.lyricsText(rawLyrics);
        int validLines = 0;
        int totalChars = 0;
        for (String line : normalized.split("\\r?\\n")) {
            String stripped = line.replaceAll("\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?\\]", "").trim();
            if (stripped.isEmpty()) continue;
            if (JapaneseDetector.isCreditOrMetaLine(stripped)) continue;
            String lower = stripped.toLowerCase(Locale.ROOT);
            if (lower.equals("instrumental") || lower.equals("纯音乐")) continue;
            validLines++;
            totalChars += stripped.length();
        }
        return validLines >= 3 && totalChars >= 20;
    }

    public static boolean looksBilingualOrNoisyLyrics(String syncedLyrics) {
        if (syncedLyrics == null || syncedLyrics.isEmpty()) return false;
        List<LrcParser.Line> lines = LrcParser.parse(syncedLyrics);
        if (lines.size() < 4) return false;
        int sameTs = 0;
        int arrowLines = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).text != null && lines.get(i).text.contains("→")) {
                arrowLines++;
            }
            if (i > 0 && Math.abs(lines.get(i).timeMs - lines.get(i - 1).timeMs) <= 20) {
                sameTs++;
            }
        }
        return sameTs * 5 >= lines.size() || arrowLines >= 3;
    }

    public static FetchLyricsResult fetchLyrics(String title, String artist, double durationSec) {
        if (!isSearchableTitle(title)) {
            return new FetchLyricsResult(null, null, false, null, null, false);
        }

        String bestPlain = null;
        boolean hadError = false;

        // 1. LRCLIB exact get + search
        try {
            List<ScoredCandidate> lrcCandidates = queryLrclib(title, artist, durationSec);
            for (ScoredCandidate cand : lrcCandidates) {
                String synced = cand.payload.optString("syncedLyrics", "");
                if (!synced.isEmpty() && !LrcParser.parse(synced).isEmpty() && isValidLyricsContent(synced)) {
                    return new FetchLyricsResult(synced, "lrclib", true, null, null, false);
                }
                if (bestPlain == null) {
                    String plain = cand.payload.optString("plainLyrics", "");
                    if (isValidLyricsContent(plain)) {
                        bestPlain = plain;
                    }
                }
            }
        } catch (BlockedException blocked) {
            hadError = true;
        }

        // 2. NetEase search + lyric (returns synced LRC and optional romalrc together)
        try {
            List<ScoredCandidate> neCandidates = queryNeteaseCandidates(title, artist, durationSec);
            int limit = Math.min(3, neCandidates.size());
            for (int i = 0; i < limit; i++) {
                long songId = neCandidates.get(i).payload.optLong("id", -1);
                if (songId <= 0) continue;
                JSONObject lyricResp = fetchNeteaseLyricJson(songId);
                if (lyricResp == null) continue;
                String rawLrc = optNestedString(lyricResp, "lrc", "lyric");
                String normalizedLrc = PeerLyrics.lyricsText(rawLrc);
                if (!LrcParser.parse(normalizedLrc).isEmpty() && isValidLyricsContent(normalizedLrc)) {
                    String rawRoma = optNestedString(lyricResp, "romalrc", "lyric");
                    return new FetchLyricsResult(normalizedLrc, "netease", true,
                            normalizedLrc, rawRoma.isBlank() ? null : rawRoma, false);
                }
            }
        } catch (BlockedException blocked) {
            hadError = true;
        }

        // 3. Fallback to LRCLIB plain lyrics if both sources lacked valid synced LRC
        if (bestPlain != null) {
            return new FetchLyricsResult(bestPlain, "lrclib", false, null, null, false);
        }
        return new FetchLyricsResult(null, null, false, null, null, hadError);
    }

    public static FetchRomajiResult fetchNeteaseRomaji(String title, String artist, double durationSec,
                                                      List<LrcParser.Line> localLines) {
        if (!isSearchableTitle(title) || localLines == null || localLines.isEmpty()) {
            return new FetchRomajiResult(java.util.Collections.emptyMap(), false);
        }
        try {
            List<ScoredCandidate> neCandidates = queryNeteaseCandidates(title, artist, durationSec);
            int limit = Math.min(3, neCandidates.size());
            for (int i = 0; i < limit; i++) {
                long songId = neCandidates.get(i).payload.optLong("id", -1);
                if (songId <= 0) continue;
                JSONObject lyricResp = fetchNeteaseLyricJson(songId);
                if (lyricResp == null) continue;
                String rawLrc = optNestedString(lyricResp, "lrc", "lyric");
                String rawRoma = optNestedString(lyricResp, "romalrc", "lyric");
                if (rawRoma.isBlank()) continue;
                Map<String, String> aligned = RomajiAligner.align(localLines, rawLrc, rawRoma);
                if (!aligned.isEmpty()) {
                    return new FetchRomajiResult(aligned, false);
                }
            }
            return new FetchRomajiResult(java.util.Collections.emptyMap(), false);
        } catch (BlockedException blocked) {
            return new FetchRomajiResult(java.util.Collections.emptyMap(), true);
        }
    }

    private static List<ScoredCandidate> queryLrclib(String title, String artist, double durationSec)
            throws BlockedException {
        List<ScoredCandidate> out = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        String ua = "KingOfKge/" + BuildConfig.VERSION_NAME + " (https://github.com/ryotakx/king-of-kge)";

        List<String> artists = artistTokens(artist);
        String primaryArtist = artists.isEmpty() ? "" : artists.get(0);

        if (!primaryArtist.isEmpty() && durationSec > 0) {
            String url = LRCLIB_BASE + "/get?track_name=" + enc(title)
                    + "&artist_name=" + enc(primaryArtist)
                    + "&duration=" + Math.round(durationSec);
            HttpReply reply = httpGet(url, ua, null);
            if (reply.isBlockedOrServerError()) throw new BlockedException();
            if (reply.status == 200) {
                try {
                    JSONObject obj = new JSONObject(reply.body);
                    long id = obj.optLong("id", -1);
                    if (id <= 0 || seenIds.add(id)) {
                        addIfMatch(out, obj, title, artist, durationSec, false);
                    }
                } catch (JSONException ignored) {
                }
            }
        }

        boolean hasCleanSynced = false;
        for (ScoredCandidate cand : out) {
            String synced = cand.payload.optString("syncedLyrics", "");
            if (!synced.isEmpty() && !looksBilingualOrNoisyLyrics(synced)) {
                hasCleanSynced = true;
                break;
            }
        }

        if (!hasCleanSynced) {
            StringBuilder url = new StringBuilder(LRCLIB_BASE + "/search?track_name=" + enc(title));
            if (!primaryArtist.isEmpty()) {
                url.append("&artist_name=").append(enc(primaryArtist));
            }
            HttpReply reply = httpGet(url.toString(), ua, null);
            if (reply.isBlockedOrServerError()) throw new BlockedException();
            if (reply.status == 200) {
                try {
                    JSONArray arr = new JSONArray(reply.body);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject obj = arr.optJSONObject(i);
                        if (obj == null) continue;
                        long id = obj.optLong("id", -1);
                        if (id > 0 && !seenIds.add(id)) continue;
                        addIfMatch(out, obj, title, artist, durationSec, false);
                    }
                } catch (JSONException ignored) {
                }
            }
        }
        out.sort((a, b) -> Double.compare(b.score, a.score));
        return out;
    }

    private static List<ScoredCandidate> queryNeteaseCandidates(String title, String artist, double durationSec)
            throws BlockedException {
        List<String> artists = artistTokens(artist);
        String query = artists.isEmpty() ? title : (title + " " + artists.get(0));
        String url = NETEASE_SEARCH + "?s=" + enc(query) + "&type=1&limit=8";
        HttpReply reply = httpGet(url, "Mozilla/5.0", "https://music.163.com/");
        if (reply.isBlockedOrServerError()) throw new BlockedException();
        List<ScoredCandidate> out = new ArrayList<>();
        if (reply.status != 200) return out;
        try {
            JSONObject root = new JSONObject(reply.body);
            int code = root.optInt("code", 200);
            if (code == -460 || code == 406 || code == 429 || code >= 500) throw new BlockedException();
            JSONObject result = root.optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            if (songs == null) return out;
            for (int i = 0; i < songs.length(); i++) {
                JSONObject song = songs.optJSONObject(i);
                if (song != null) addIfMatch(out, song, title, artist, durationSec, true);
            }
        } catch (JSONException ignored) {
        }
        out.sort((a, b) -> Double.compare(b.score, a.score));
        return out;
    }

    private static JSONObject fetchNeteaseLyricJson(long songId) throws BlockedException {
        String url = NETEASE_LYRIC + "?id=" + songId + "&lv=-1&tv=-1&rv=-1";
        HttpReply reply = httpGet(url, "Mozilla/5.0", "https://music.163.com/");
        if (reply.isBlockedOrServerError()) throw new BlockedException();
        if (reply.status != 200) return null;
        try {
            JSONObject root = new JSONObject(reply.body);
            int code = root.optInt("code", 200);
            if (code == -460 || code == 406 || code == 429 || code >= 500) throw new BlockedException();
            return root;
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static void addIfMatch(List<ScoredCandidate> out, JSONObject obj,
                                   String localTitle, String localArtist, double localDurationSec,
                                   boolean netease) {
        if (!netease && obj.optBoolean("instrumental", false)) return;
        String candTitle = netease ? obj.optString("name", "") : obj.optString("trackName", "");
        String candArtist;
        double candDurationSec;
        if (netease) {
            candDurationSec = obj.optDouble("duration", 0.0) / 1000.0;
            JSONArray artists = obj.optJSONArray("artists");
            if (artists != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < artists.length(); i++) {
                    JSONObject a = artists.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (!name.isEmpty()) {
                        if (sb.length() > 0) sb.append(" / ");
                        sb.append(name);
                    }
                }
                candArtist = sb.toString();
            } else {
                candArtist = "";
            }
        } else {
            candArtist = obj.optString("artistName", "");
            candDurationSec = obj.optDouble("duration", 0.0);
        }
        double score = scoreCandidate(localTitle, localArtist, localDurationSec,
                candTitle, candArtist, candDurationSec);
        if (score >= 0) {
            if (!netease) {
                String synced = obj.optString("syncedLyrics", "");
                if (!synced.isEmpty()) {
                    score += 10.0;
                    if (looksBilingualOrNoisyLyrics(synced)) {
                        score -= 35.0;
                    }
                }
            }
            out.add(new ScoredCandidate(score, obj));
        }
    }

    private static String optNestedString(JSONObject root, String objKey, String fieldKey) {
        JSONObject child = root.optJSONObject(objKey);
        if (child == null) return "";
        String value = child.optString(fieldKey, "");
        return "null".equals(value) ? "" : value;
    }

    private static HttpReply httpGet(String rawUrl, String userAgent, String referer) {
        String currentUrl = rawUrl;
        for (int hop = 0; hop < 3; hop++) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(currentUrl);
                if (!"https".equalsIgnoreCase(url.getProtocol())) {
                    return new HttpReply(0, "", true);
                }
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(TIMEOUT_MS);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", userAgent);
                if (referer != null) conn.setRequestProperty("Referer", referer);

                int status = conn.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isEmpty()) return new HttpReply(status, "", true);
                    URL next = new URL(url, location);
                    if (!"https".equalsIgnoreCase(next.getProtocol())) return new HttpReply(0, "", true);
                    currentUrl = next.toString();
                    continue;
                }
                InputStream stream = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
                String body = stream == null ? "" : readLimitedUtf8(stream);
                return new HttpReply(status, body, false);
            } catch (IOException e) {
                return new HttpReply(0, "", true);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return new HttpReply(0, "", true);
    }

    private static String readLimitedUtf8(InputStream input) throws IOException {
        try (InputStream in = input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int count;
            while ((count = in.read(buf)) != -1) {
                total += count;
                if (total > MAX_RESPONSE_BYTES) throw new IOException("Response too large");
                out.write(buf, 0, count);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String enc(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException impossible) {
            return "";
        }
    }

    private static String compactAlnum(String text) {
        if (text == null) return "";
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(nfkc.length());
        for (int i = 0; i < nfkc.length(); ) {
            int cp = nfkc.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) sb.appendCodePoint(cp);
        }
        return sb.toString();
    }

    private static double similarity(String a, String b) {
        int maxLen = Math.max(a.length(), b.length());
        if (maxLen == 0) return 1.0;
        int dist = levenshtein(a, b);
        return 1.0 - ((double) dist / maxLen);
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[b.length()];
    }

    private static final class BlockedException extends Exception {}
}

package dev.kareoke.prototype;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.*;

/** Temporary, user-started Wi-Fi import, with browser-side file filtering. */
public final class PhoneTransferServer implements AutoCloseable {
    public interface Listener { void update(String message, boolean finished); }
    private static final String TAG = "KareokeTransfer";
    private static final long MAX_TOTAL=800L*1024*1024, MAX_FILE=300L*1024*1024;
    static final int PORT = 53987;
    private final Context context; private final LibraryRepository library; private final Listener listener;
    private final ExecutorService worker=Executors.newFixedThreadPool(2);
    private final Object requestLock = new Object();
    private final ServerSocket server, usbServer; private final String host;
    public static final class WifiUnavailableException extends IOException {
        WifiUnavailableException() {
            super(LocaleUtil.appStr(R.string.server_wifi_unavailable, "Wi-Fi is not connected or has no IPv4 address"));
        }
    }
    private volatile boolean running=true; private volatile Socket activeSocket;

    public PhoneTransferServer(Context context, LibraryRepository library, Listener listener) throws IOException {
        this(context, library, listener, false);
    }

    PhoneTransferServer(Context context, LibraryRepository library, Listener listener, boolean usbOnly) throws IOException {
        this.context=context.getApplicationContext(); this.library=library; this.listener=listener;
        ConnectivityManager cm=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        InetAddress address=null;
        for (Network network : usbOnly ? new Network[0] : cm.getAllNetworks()) {
            NetworkCapabilities caps=cm.getNetworkCapabilities(network);
            LinkProperties lp=cm.getLinkProperties(network);
            if (caps==null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || lp==null) continue;
            for (LinkAddress a:lp.getLinkAddresses()) if (a.getAddress() instanceof Inet4Address && !a.getAddress().isLoopbackAddress() && !a.getAddress().isLinkLocalAddress()) { address=a.getAddress(); break; }
            if (address!=null) break;
        }
        ServerSocket listenerSocket = address == null ? null : new ServerSocket();
        ServerSocket usbSocket = new ServerSocket();
        try {
            usbSocket.setReuseAddress(true);
            usbSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8);
            if (listenerSocket != null) {
                listenerSocket.setReuseAddress(true);
                listenerSocket.bind(new InetSocketAddress(address, PORT), 8);
            }
        } catch (BindException e) {
            try { usbSocket.close(); if (listenerSocket != null) listenerSocket.close(); } catch (IOException ignored) { }
            throw new IOException(LocaleUtil.appStr(R.string.server_port_in_use, "Port %1$d unavailable", PORT), e);
        } catch (IOException e) {
            try { usbSocket.close(); if (listenerSocket != null) listenerSocket.close(); } catch (IOException ignored) { }
            throw e;
        }
        server = listenerSocket;
        usbServer = usbSocket;
        host=address == null ? null : address.getHostAddress()+":"+PORT;
        AccompanimentJobs.beginComputerTransfer(this.context);
        if (server != null) worker.execute(() -> accept(server));
        worker.execute(() -> accept(usbServer));
    }
    public String url() { return host == null ? null : "http://"+host; }
    private void accept(ServerSocket source) {
        while (running) {
            try (Socket socket=source.accept()) {
                synchronized (requestLock) {
                    if (!running) return;
                    activeSocket=socket;
                    socket.setSoTimeout(30000);
                    Log.i(TAG, "client connected");
                    try { handle(socket); } finally { activeSocket = null; }
                }
            } catch (Exception error) {
                if (running) {
                    Log.e(TAG, "request failed", error);
                    listener.update(lctx().getString(R.string.server_error, error.getMessage()), false);
                }
            }
        }
    }
    private Context lctx() { return LocaleUtil.localized(context); }
    private static String line(Context lctx, InputStream in) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream(); int c;
        while ((c=in.read())!=-1) { if(c=='\n') break; if(c!='\r')out.write(c); if(out.size()>16384)throw new IOException(lctx.getString(R.string.server_header_too_long)); }
        if(c==-1 && out.size()==0) throw new EOFException(); return out.toString("UTF-8");
    }
    private static Map<String,String> headers(Context lctx, InputStream in) throws IOException {
        Map<String,String> h=new HashMap<>(); for(int n=0;n<100;n++){ String x=line(lctx, in); if(x.isEmpty())return h; int p=x.indexOf(':'); if(p<1)throw new IOException(lctx.getString(R.string.server_header_invalid)); h.put(x.substring(0,p).toLowerCase(Locale.ROOT),x.substring(p+1).trim()); } throw new IOException(lctx.getString(R.string.server_headers_too_many));
    }
    private void handle(Socket socket) throws Exception {
        Context lctx = lctx();
        InputStream in=new BufferedInputStream(socket.getInputStream(),65536); OutputStream out=socket.getOutputStream();
        String[] request=line(lctx, in).split(" "); if(request.length<2) return; Map<String,String> h=headers(lctx, in);
        String rawTarget = request[1];
        int queryIdx = rawTarget.indexOf('?');
        String path = queryIdx >= 0 ? rawTarget.substring(0, queryIdx) : rawTarget;
        Log.i(TAG, request[0] + " " + path);
        if (!isAllowedRequestHeaders(h, host)) {
            respond(out, 403, "Forbidden", "text/plain");
            return;
        }
        if ("GET".equals(request[0]) && "/library-models".equals(path)) {
            JSONArray tracks = new JSONArray();
            for (TrackEntity track : library.listTracksBlocking()) {
                JSONObject item = new JSONObject();
                item.put("sha256", library.currentFileHash(track));
                item.put("audio_sha256", library.currentFlacAudioHash(track));
                item.put("name", track.displayName);
                item.put("model", library.accompanimentModel(track));
                tracks.put(item);
            }
            respond(out, 200, tracks.toString(), "application/json");
            return;
        }
        if ("GET".equals(request[0]) && ("/transfer-filter.js".equals(path) || "/transfer.css".equals(path))) {
            boolean script = "/transfer-filter.js".equals(path);
            respond(out, 200, assetText(script ? (LocaleUtil.isEnglish(lctx) ? "transfer/filter-en.js" : "transfer/filter.js") : "transfer/transfer.css"),
                    script ? "application/javascript" : "text/css");
            return;
        }
        boolean jsonUpload = "/upload".equals(path);
        if (!path.equals("/") && !jsonUpload) {respond(out,404,lctx.getString(R.string.server_link_invalid));return;}
        if ("GET".equals(request[0]) && !jsonUpload) {respond(out,200,page(lctx));return;}
        if(!"POST".equals(request[0])) {respond(out,405,lctx.getString(R.string.server_method_unsupported));return;}
        String type=h.getOrDefault("content-type","");
        String boundary=extractMultipartBoundary(type);
        if(boundary==null || h.containsKey("transfer-encoding")) {
            if(type.toLowerCase(Locale.ROOT).startsWith("multipart/form-data") && !h.containsKey("transfer-encoding")) {
                respond(out,400,lctx.getString(R.string.server_boundary_invalid));
            } else {
                respond(out,400,lctx.getString(R.string.server_upload_unsupported));
            }
            return;
        }
        long len; try {len=Long.parseLong(h.getOrDefault("content-length","-1"));}catch(NumberFormatException e){len=-1;}
        if(len<0||len>MAX_TOTAL){respond(out,413,lctx.getString(R.string.server_upload_too_large));return;}
        long availableBytes = new android.os.StatFs(context.getFilesDir().getAbsolutePath()).getAvailableBytes();
        if (availableBytes < len + 50L * 1024 * 1024) {
            respond(out,413,lctx.getString(R.string.server_upload_too_large));
            return;
        }
        File stage=new File(context.getCacheDir(),"phone-import-"+UUID.randomUUID()); if(!stage.mkdir())throw new IOException(lctx.getString(R.string.server_temp_dir_failed));
        try {
            listener.update(lctx.getString(R.string.server_uploading),false);
            List<Part> parts=readParts(lctx, new LimitedInput(in,len,lctx),boundary,stage);
            ImportResult result=importParts(lctx, parts,stage);
            if (jsonUpload) respond(out,200,result.json(lctx),"application/json");
            else respond(out,200,resultPage(lctx, result.message(lctx)));
            listener.update(result.phoneMessage(lctx),true);
        } catch(Exception e){
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (jsonUpload) {
                ImportResult failure = new ImportResult();
                failure.failed = 1;
                failure.detail = msg;
                respond(out, 400, failure.json(lctx), "application/json");
            } else {
                respond(out,400,lctx.getString(R.string.server_item_failed, "", escape(msg)));
            }
            listener.update(lctx.getString(R.string.err_import_failed, msg),true);
        }
        finally {File[] files=stage.listFiles();if(files!=null)for(File f:files)f.delete();stage.delete();}
    }

    static boolean isAllowedRequestHeaders(Map<String, String> headers, String lanHost) {
        if (headers == null) return false;
        Set<String> allowedHosts = new HashSet<>();
        allowedHosts.add("127.0.0.1");
        allowedHosts.add("localhost");
        if (lanHost != null && !lanHost.isEmpty()) {
            int colon = lanHost.indexOf(':');
            allowedHosts.add((colon >= 0 ? lanHost.substring(0, colon) : lanHost).toLowerCase(Locale.ROOT));
        }
        String hostHeader = headers.get("host");
        if (hostHeader != null && !hostHeader.isBlank()) {
            String hostOnly = hostHeader.trim().toLowerCase(Locale.ROOT);
            int colon = hostOnly.lastIndexOf(':');
            if (colon >= 0) hostOnly = hostOnly.substring(0, colon);
            if (!allowedHosts.contains(hostOnly)) return false;
        }
        String fetchSite = headers.get("sec-fetch-site");
        if (fetchSite != null && "cross-site".equalsIgnoreCase(fetchSite.trim())) {
            return false;
        }
        String origin = headers.get("origin");
        if (origin != null && !origin.isBlank()) {
            String trimmed = origin.trim();
            if ("null".equalsIgnoreCase(trimmed)) return false;
            try {
                URI uri = URI.create(trimmed);
                if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
                String originHost = uri.getHost();
                if (originHost == null || !allowedHosts.contains(originHost.toLowerCase(Locale.ROOT))) return false;
                if (uri.getPort() != PORT) return false;
            } catch (Exception invalid) {
                return false;
            }
        }
        return true;
    }

    static String extractMultipartBoundary(String contentType) {
        if (contentType == null) return null;
        String lower = contentType.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("multipart/form-data")) return null;
        String[] params = contentType.split(";");
        for (int i = 1; i < params.length; i++) {
            String param = params[i].trim();
            int eq = param.indexOf('=');
            if (eq <= 0) continue;
            if ("boundary".equals(param.substring(0, eq).trim().toLowerCase(Locale.ROOT))) {
                String value = param.substring(eq + 1).trim();
                if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
                    value = value.substring(1, value.length() - 1);
                }
                if (value.isEmpty() || value.length() > 200 || value.contains("\r") || value.contains("\n")) {
                    return null;
                }
                return value;
            }
        }
        return null;
    }
    private static final class Part {String name;File file;Part(String n,File f){name=n;file=f;}}
    private static final class LimitedInput extends FilterInputStream {
        long remaining; final Context lctx;
        LimitedInput(InputStream in,long n,Context lctx){super(in);remaining=n;this.lctx=lctx;}
        @Override public int read() throws IOException {if(remaining==0)return -1;int c=super.read();if(c==-1)throw new EOFException(lctx.getString(R.string.server_upload_eof));remaining--;return c;}
        @Override public int read(byte[] b,int off,int len) throws IOException {
            if (len == 0) return 0;
            if (remaining == 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            int n = super.read(b, off, toRead);
            if (n == -1) throw new EOFException(lctx.getString(R.string.server_upload_eof));
            remaining -= n;
            return n;
        }
    }
    private static List<Part> readParts(Context lctx, InputStream in, String boundary, File stage) throws IOException {
        MultipartScanner scanner = new MultipartScanner(in);
        if (!scanner.readLine(lctx).equals("--" + boundary))
            throw new IOException(lctx.getString(R.string.server_upload_invalid));
        byte[] marker = ("\r\n--" + boundary).getBytes(StandardCharsets.US_ASCII);
        List<Part> parts = new ArrayList<>();
        boolean end = false;
        while (!end) {
            Map<String, String> headers = scanner.readHeaders(lctx);
            String cd = headers.getOrDefault("content-disposition", "");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:^|;)\\s*filename=\"([^\"]*)\"").matcher(cd);
            String name = m.find() ? m.group(1) : "";
            name = name.replace('\\', '/');
            name = name.substring(name.lastIndexOf('/') + 1);
            File file = new File(stage, UUID.randomUUID() + ".part");
            try (OutputStream dest = new BufferedOutputStream(new FileOutputStream(file), 65536)) {
                scanner.copyUntilMarker(lctx, dest, marker);
            }
            int a = scanner.readByte();
            int b = scanner.readByte();
            if (a == '-' && b == '-') end = true;
            else if (a != '\r' || b != '\n')
                throw new IOException(lctx.getString(R.string.server_boundary_corrupt));
            if (!name.isEmpty()) parts.add(new Part(name, file));
            else file.delete();
            if (parts.size() > 1000) throw new IOException(lctx.getString(R.string.server_too_many_files));
        }
        return parts;
    }

    private static final class MultipartScanner {
        private final InputStream src;
        private final byte[] buf = new byte[65536];
        private int pos = 0;
        private int limit = 0;

        MultipartScanner(InputStream src) { this.src = src; }

        int readByte() throws IOException {
            if (pos >= limit) {
                int n = src.read(buf, 0, buf.length);
                if (n < 0) return -1;
                pos = 0;
                limit = n;
            }
            return buf[pos++] & 0xff;
        }

        String readLine(Context lctx) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int c, prev = -1;
            while ((c = readByte()) != -1) {
                if (c == '\n') {
                    if (prev == '\r') {
                        byte[] raw = b.toByteArray();
                        return new String(raw, 0, raw.length - 1, StandardCharsets.UTF_8);
                    }
                    return b.toString("UTF-8");
                }
                b.write(c);
                prev = c;
                if (b.size() > 8192) throw new IOException(lctx.getString(R.string.server_header_too_long));
            }
            throw new EOFException(lctx.getString(R.string.server_upload_eof));
        }

        Map<String, String> readHeaders(Context lctx) throws IOException {
            Map<String, String> h = new HashMap<>();
            for (int i = 0; i < 64; i++) {
                String row = readLine(lctx);
                if (row.isEmpty()) return h;
                int sep = row.indexOf(':');
                if (sep > 0) h.put(row.substring(0, sep).trim().toLowerCase(Locale.ROOT), row.substring(sep + 1).trim());
            }
            throw new IOException(lctx.getString(R.string.server_headers_too_many));
        }

        void copyUntilMarker(Context lctx, OutputStream dest, byte[] marker) throws IOException {
            long size = 0;
            final int mlen = marker.length;
            while (true) {
                while (limit - pos < mlen) {
                    int rem = limit - pos;
                    if (rem > 0 && pos > 0) System.arraycopy(buf, pos, buf, 0, rem);
                    pos = 0;
                    limit = rem;
                    int n = src.read(buf, limit, buf.length - limit);
                    if (n < 0) throw new EOFException(lctx.getString(R.string.server_upload_eof));
                    limit += n;
                }
                int match = indexOf(buf, pos, limit, marker);
                if (match >= 0) {
                    int chunk = match - pos;
                    if (chunk > 0) {
                        size += chunk;
                        if (size > MAX_FILE) throw new IOException(lctx.getString(R.string.server_file_too_large));
                        dest.write(buf, pos, chunk);
                    }
                    pos = match + mlen;
                    return;
                }
                int safeEnd = limit - (mlen - 1);
                int chunk = safeEnd - pos;
                if (chunk > 0) {
                    size += chunk;
                    if (size > MAX_FILE) throw new IOException(lctx.getString(R.string.server_file_too_large));
                    dest.write(buf, pos, chunk);
                    pos = safeEnd;
                }
            }
        }

        private static int indexOf(byte[] hay, int start, int end, byte[] needle) {
            byte first = needle[0];
            int max = end - needle.length;
            for (int i = start; i <= max; i++) {
                if (hay[i] != first) continue;
                boolean matched = true;
                for (int j = 1; j < needle.length; j++) {
                    if (hay[i + j] != needle[j]) {
                        matched = false;
                        break;
                    }
                }
                if (matched) return i;
            }
            return -1;
        }
    }
    private static final class ImportResult {
        int added, reused, failed, conflicts;
        String detail;
        String message(Context lctx) { return lctx.getString(R.string.server_result_summary, added, reused, failed, conflicts, detail); }
        String phoneMessage(Context lctx) {
            return detail == null || detail.isBlank() ? lctx.getString(R.string.server_no_songs) : detail.trim();
        }
        String json(Context lctx) throws org.json.JSONException {
            JSONObject obj = new JSONObject();
            obj.put("added", added); obj.put("reused", reused); obj.put("failed", failed);
            obj.put("conflicts", conflicts); obj.put("message", message(lctx));
            return obj.toString();
        }
    }
    private ImportResult importParts(Context lctx, List<Part> parts, File stage) {
        Map<String,List<Part>> lyrics=new HashMap<>();
        Map<String,List<Part>> accompaniments = new HashMap<>();
        for (Part p : parts) if (isAccompaniment(p.name))
            accompaniments.computeIfAbsent(key(p.name.replaceFirst("(?i)\\.instrumental(?=\\.flac$)", "")), k -> new ArrayList<>()).add(p);
        for(Part p:parts)if(p.name.toLowerCase(Locale.ROOT).endsWith(".lrc")) lyrics.computeIfAbsent(key(p.name),k->new ArrayList<>()).add(p);
        Map<String,Integer> audioNames=new HashMap<>();
        for(Part p:parts){String n=p.name.toLowerCase(Locale.ROOT);if(!isAccompaniment(p.name) && (n.endsWith(".ncm")||n.endsWith(".flac")||n.endsWith(".mp3")||n.endsWith(".m4a")||n.endsWith(".aac")||n.endsWith(".wav")))audioNames.put(key(p.name),audioNames.getOrDefault(key(p.name),0)+1);}
        int ok=0,reused=0,failed=0,conflict=0;StringBuilder detail=new StringBuilder();
        List<String> autoFetchIds = new ArrayList<>();
        for(Part p:parts){if(!running || Thread.currentThread().isInterrupted())break; String low=p.name.toLowerCase(Locale.ROOT);if(isAccompaniment(p.name) || !(low.endsWith(".ncm")||low.endsWith(".flac")||low.endsWith(".mp3")||low.endsWith(".m4a")||low.endsWith(".aac")||low.endsWith(".wav")))continue;
            File audio=p.file;try{
                if(low.endsWith(".ncm")){audio=new File(stage,UUID.randomUUID()+".decoded");NcmDecoder.decode(p.file,audio);}
                boolean existed=library.audioAlreadyPresentBlocking(audio);
                TrackEntity track=library.importSyncedAudioBlocking(audio,p.name.replaceFirst("(?i)\\.ncm$", ""));
                List<Part> companion = accompaniments.get(key(p.name));
                if (companion != null) {
                    if (companion.size() != 1 || audioNames.getOrDefault(key(p.name), 0) != 1)
                        throw new IOException(lctx.getString(R.string.server_accomp_ambiguous));
                    library.importComputerAccompanimentBlocking(track, companion.get(0).file);
                }
                if(existed) reused++; else ok++; detail.append(lctx.getString(existed ? R.string.server_item_exists : R.string.server_item_imported, p.name)).append('\n');
                boolean shouldAutoFetch = !existed;
                List<Part> matches=lyrics.get(key(p.name));
                if(matches!=null && (matches.size()!=1 || audioNames.getOrDefault(key(p.name),0)!=1)) {
                    conflict++; detail.append(lctx.getString(R.string.server_lyrics_ambiguous, p.name)).append('\n');
                } else if(matches!=null) try {
                    String sourceText=readText(lctx, matches.get(0).file);
                    String text=normalizeLyrics(sourceText);
                    LibraryRepository.SyncedLyricsResult r=library.importPhoneLyricsBlocking(track,sourceText,text);
                    if(r.conflict){conflict++;detail.append(lctx.getString(R.string.server_lyrics_conflict, p.name)).append('\n');}
                    else if(r.updated) { shouldAutoFetch = true; }
                } catch(Exception lyricError) { conflict++; detail.append(lctx.getString(R.string.server_lyrics_failed, p.name)).append('\n'); }
                if (shouldAutoFetch || library.getLyricsBlocking(track.id) == null) {
                    autoFetchIds.add(track.id);
                }
            }catch(Exception e){failed++;detail.append(lctx.getString(R.string.server_item_failed, p.name, e.getMessage() == null ? "" : e.getMessage())).append('\n');}
            finally{if(audio!=p.file)audio.delete();}
        }
        if (!autoFetchIds.isEmpty()) {
            AutoLyricsCoordinator.get(context).enqueueAuto(autoFetchIds);
        }
        ImportResult result = new ImportResult();
        result.added = ok; result.reused = reused; result.failed = failed;
        result.conflicts = conflict; result.detail = detail.toString();
        return result;
    }
    private static boolean isAccompaniment(String name) { return name.toLowerCase(Locale.ROOT).endsWith(".instrumental.flac"); }
    private static String key(String name){return Normalizer.normalize(name.replaceFirst("\\.[^.]+$", ""),Normalizer.Form.NFC).toLowerCase(Locale.ROOT);}
    private static String readText(Context lctx, File f) throws IOException {
        if (f.length() > 2L * 1024 * 1024) throw new IOException(lctx.getString(R.string.server_lyrics_too_large));
        byte[] data = Files.readAllBytes(f.toPath());
        return LibraryRepository.decodeLyricsBytes(data);
    }
    private static String normalizeLyrics(String text) {
        StringBuilder result=new StringBuilder();for(String line:text.split("\\r?\\n")) {if(line.startsWith("{"))try{JSONObject j=new JSONObject(line);long ms=j.getLong("t");JSONArray arr=j.getJSONArray("c");StringBuilder lyric=new StringBuilder();for(int i=0;i<arr.length();i++)lyric.append(arr.getJSONObject(i).optString("tx",""));line=String.format(Locale.ROOT,"[%02d:%02d.%03d]%s",ms/60000,ms/1000%60,ms%1000,lyric);}catch(Exception ignored){} result.append(line).append('\n');}return result.toString();
    }
    private String assetText(String name) throws IOException {
        try (InputStream asset = context.getAssets().open(name)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int count;
            while ((count = asset.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return bytes.toString("UTF-8");
        }
    }
    private String page(Context lctx) throws IOException { return assetText(LocaleUtil.isEnglish(lctx) ? "transfer/index-en.html" : "transfer/index.html"); }
    private String resultPage(Context lctx, String result) {
        String lang = LocaleUtil.isEnglish(lctx) ? "en" : "zh-CN";
        return "<!doctype html><html lang=" + lang + "><meta charset=utf-8><meta name=viewport content='width=device-width, initial-scale=1'>" +
                "<title>" + escape(lctx.getString(R.string.server_result_title)) + "</title><link rel=stylesheet href='/transfer.css'><body><div class=shell>" +
                "<header class=topbar><a class=brand href='/'><span class=brand-mark aria-hidden=true>♪</span><span>" + escape(lctx.getString(R.string.app_display_name)) + "</span></a><span class=topbar-label>" + escape(lctx.getString(R.string.server_result_topbar)) + "</span></header>" +
                "<main class=result><h1>" + escape(lctx.getString(R.string.server_result_heading)) + "</h1><pre>" + escape(result) + "</pre>" +
                "<a class=result-link href='/'>" + escape(lctx.getString(R.string.server_continue_import)) + "</a></main></div></body></html>";
    }
    private static String escape(String s){return s==null?"":s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
    private static void respond(OutputStream out,int status,String text)throws IOException { respond(out, status, text, "text/html"); }
    private static void respond(OutputStream out,int status,String text,String contentType)throws IOException {byte[] body=text.getBytes(StandardCharsets.UTF_8);String headers="HTTP/1.1 "+status+" "+(status==200?"OK":"Error")+"\r\nContent-Type: "+contentType+"; charset=utf-8\r\nContent-Length: "+body.length+"\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: same-origin\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'\r\n\r\n";out.write(headers.getBytes(StandardCharsets.US_ASCII));out.write(body);out.flush();}
    @Override public void close(){running=false;try{if(server!=null)server.close();usbServer.close();if(activeSocket!=null)activeSocket.close();}catch(IOException ignored){} worker.shutdownNow();AccompanimentJobs.endComputerTransfer(context);}
}

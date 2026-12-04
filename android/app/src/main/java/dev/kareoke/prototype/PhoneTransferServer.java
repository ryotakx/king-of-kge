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
        WifiUnavailableException() { super("Wi-Fi 尚未连接或没有可用的 IPv4 地址"); }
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
            throw new IOException("端口 " + PORT + " 无法使用，可能已被占用", e);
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
        Log.i(TAG, request[0] + " " + request[1]);
        if ("GET".equals(request[0]) && "/library-models".equals(request[1])) {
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
        if ("GET".equals(request[0]) && ("/transfer-filter.js".equals(request[1]) || "/transfer.css".equals(request[1]))) {
            boolean script = "/transfer-filter.js".equals(request[1]);
            respond(out, 200, assetText(script ? (LocaleUtil.isEnglish(lctx) ? "transfer/filter-en.js" : "transfer/filter.js") : "transfer/transfer.css"),
                    script ? "application/javascript" : "text/css");
            return;
        }
        boolean jsonUpload = "/upload".equals(request[1]);
        if (!request[1].equals("/") && !jsonUpload) {respond(out,404,lctx.getString(R.string.server_link_invalid));return;}
        if ("GET".equals(request[0]) && !jsonUpload) {respond(out,200,page(lctx));return;}
        if(!"POST".equals(request[0])) {respond(out,405,lctx.getString(R.string.server_method_unsupported));return;}
        String type=h.getOrDefault("content-type",""); int idx=type.indexOf("boundary=");
        if(!type.toLowerCase(Locale.ROOT).startsWith("multipart/form-data") || idx<0 || h.containsKey("transfer-encoding")) {respond(out,400,lctx.getString(R.string.server_upload_unsupported));return;}
        long len; try {len=Long.parseLong(h.getOrDefault("content-length","-1"));}catch(NumberFormatException e){len=-1;}
        if(len<0||len>MAX_TOTAL){respond(out,413,lctx.getString(R.string.server_upload_too_large));return;}
        String boundary=type.substring(idx+9).trim(); if(boundary.startsWith("\"")&&boundary.endsWith("\""))boundary=boundary.substring(1,boundary.length()-1);
        if(boundary.isEmpty()||boundary.length()>200||boundary.contains("\r")||boundary.contains("\n")){respond(out,400,lctx.getString(R.string.server_boundary_invalid));return;}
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
            respond(out,400,lctx.getString(R.string.server_item_failed, "", escape(msg)));
            listener.update(lctx.getString(R.string.err_import_failed, msg),true);
        }
        finally {File[] files=stage.listFiles();if(files!=null)for(File f:files)f.delete();stage.delete();}
    }
    private static final class Part {String name;File file;Part(String n,File f){name=n;file=f;}}
    private static final class LimitedInput extends FilterInputStream {
        long remaining; final Context lctx;
        LimitedInput(InputStream in,long n,Context lctx){super(in);remaining=n;this.lctx=lctx;}
        @Override public int read() throws IOException {if(remaining==0)return -1;int c=super.read();if(c==-1)throw new EOFException(lctx.getString(R.string.server_upload_eof));remaining--;return c;}
    }
    private static List<Part> readParts(Context lctx, InputStream in,String boundary,File stage) throws IOException {
        if(!line(lctx, in).equals("--"+boundary))throw new IOException(lctx.getString(R.string.server_upload_invalid));
        byte[] marker=("\r\n--"+boundary).getBytes(StandardCharsets.US_ASCII);List<Part> parts=new ArrayList<>();boolean end=false;
        while(!end) {
            Map<String,String> headers=headers(lctx, in);String cd=headers.getOrDefault("content-disposition","");
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?:^|;)\\s*filename=\"([^\"]*)\"").matcher(cd);
            String name=m.find()?m.group(1):"";name=name.replace('\\','/');name=name.substring(name.lastIndexOf('/')+1);
            File file=new File(stage,UUID.randomUUID()+".part");long size=0;
            try(OutputStream dest=new BufferedOutputStream(new FileOutputStream(file),65536)) {
                byte[] window=new byte[marker.length];int count=0,start=0;
                while(true){int c=in.read();if(c<0)throw new EOFException(lctx.getString(R.string.server_upload_eof));
                    if(count==marker.length){dest.write(window[start]);size++; if(size>MAX_FILE)throw new IOException(lctx.getString(R.string.server_file_too_large));start=(start+1)%marker.length;count--;}
                    window[(start+count)%marker.length]=(byte)c;count++;
                    if(count==marker.length){boolean match=true;for(int i=0;i<count;i++)if(window[(start+i)%marker.length]!=marker[i]){match=false;break;}if(match)break;}
                }
            }
            int a=in.read(),b=in.read();if(a=='-'&&b=='-')end=true;else if(a!='\r'||b!='\n')throw new IOException(lctx.getString(R.string.server_boundary_corrupt));
            if(!name.isEmpty())parts.add(new Part(name,file));else file.delete();
            if(parts.size()>1000)throw new IOException(lctx.getString(R.string.server_too_many_files));
        }
        return parts;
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
    private static String readText(Context lctx, File f)throws IOException {if(f.length()>2L*1024*1024)throw new IOException(lctx.getString(R.string.server_lyrics_too_large));try(FileInputStream in=new FileInputStream(f)){ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] b=new byte[8192]; int n; while((n=in.read(b))!=-1)out.write(b,0,n); byte[] data=out.toByteArray(); try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data)).toString(); } catch(java.nio.charset.CharacterCodingException badUtf8) { return java.nio.charset.Charset.forName("GB18030").decode(java.nio.ByteBuffer.wrap(data)).toString(); }}}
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

package dev.kareoke.prototype;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import androidx.core.content.ContextCompat;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Owns a single phone-to-Mac connection, independently of any Activity window. */
public final class DevicePairing extends Service {
    private static final String CHANNEL = "device-transfer";
    private static final String EXTRA_QR = "qr";
    private static final int NOTIFICATION = 53988;
    private static final int BASE64 = Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP;

    enum Phase { IDLE, CONNECTING, CONNECTED, RECONNECTING }
    record State(Phase phase, boolean busy, String message) {}

    private static State state = new State(Phase.IDLE, false, "");
    private static final LinkedHashSet<Consumer<State>> observers = new LinkedHashSet<>();
    private static final LinkedHashSet<Runnable> libraryObservers = new LinkedHashSet<>();
    private static DevicePairing active;

    static void observe(Consumer<State> observer) {
        observers.add(observer);
        observer.accept(state);
    }

    static void removeObserver(Consumer<State> observer) { observers.remove(observer); }
    static void observeLibrary(Runnable observer) { libraryObservers.add(observer); }
    static void stopObservingLibrary(Runnable observer) { libraryObservers.remove(observer); }

    static void start(Context context, String code) {
        try {
            Address.read(code);
            ContextCompat.startForegroundService(context, new Intent(context, DevicePairing.class).putExtra(EXTRA_QR, code));
        } catch (Exception invalid) {
            if (active == null) {
                setState(new State(Phase.IDLE, false,
                        LocaleUtil.localized(context).getString(R.string.device_pairing_failed_rescan)));
            }
        }
    }

    static void send() {
        if (active != null && active.session != null && active.session.requestPush()) {
            setState(new State(Phase.CONNECTED, true,
                    LocaleUtil.localized(active).getString(R.string.device_pairing_preparing_send)));
        }
    }

    static void disconnect() {
        if (active == null || active.session == null) return;
        Session current = active.session;
        if (current.requestDisconnect()) {
            setState(new State(Phase.CONNECTED, true,
                    LocaleUtil.localized(active).getString(R.string.device_pairing_disconnecting)));
        } else {
            active.stopSelf();
        }
    }

    private static void setState(State value) {
        state = value;
        for (Consumer<State> observer : new ArrayList<>(observers)) observer.accept(value);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private Session session;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String code = intent == null ? null : intent.getStringExtra(EXTRA_QR);
        Address address;
        try {
            address = Address.read(code);
        } catch (Exception invalid) {
            if (session == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        Context lctx = LocaleUtil.localized(this);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, lctx.getString(R.string.device_pairing_title), NotificationManager.IMPORTANCE_LOW));
        Notification notification = notification(Phase.CONNECTING);
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION, notification);
        active = this;
        if (session != null) session.close();
        session = new Session(address);
        setState(new State(Phase.CONNECTING, false, ""));
        session.worker.start();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (session != null) session.close();
        if (active == this) {
            active = null;
            if (state.phase() != Phase.IDLE) setState(new State(Phase.IDLE, false, ""));
        }
        super.onDestroy();
    }

    private Notification notification(Phase phase) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        Context lctx = LocaleUtil.localized(this);
        int labelRes = switch (phase) {
            case CONNECTED -> R.string.device_pairing_status_connected;
            case CONNECTING -> R.string.device_pairing_status_connecting;
            default -> R.string.device_pairing_status_reconnecting;
        };
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(lctx.getString(R.string.device_pairing_title))
                .setContentText(lctx.getString(labelRes))
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build();
    }

    record Address(List<String> hosts, int port, byte[] fingerprint, String ticket, String fingerprintID) {
        static Address read(String code) throws JSONException {
            if (code == null || !code.startsWith("K2.") || code.length() > 1024) {
                throw new JSONException("Invalid QR code");
            }
            JSONObject value = new JSONObject(new String(Base64.decode(code.substring(3), BASE64), StandardCharsets.UTF_8));
            JSONArray hosts = value.getJSONArray("h");
            int port = value.getInt("p");
            String fingerprint = value.getString("f");
            String ticket = value.getString("t");
            byte[] pin = Base64.decode(fingerprint, BASE64);
            if (hosts.length() < 1 || hosts.length() > 6 || port < 1 || port > 65535
                    || pin.length != 32 || Base64.decode(ticket, BASE64).length != 24) {
                throw new JSONException("Invalid QR fields");
            }
            List<String> addresses = new ArrayList<>();
            for (int i = 0; i < hosts.length(); i++) {
                String host = hosts.getString(i);
                if (!host.matches("([0-9]{1,3}\\.){3}[0-9]{1,3}")) throw new JSONException("Invalid IP");
                for (String part : host.split("\\.")) {
                    if (Integer.parseInt(part) > 255) throw new JSONException("Invalid IP");
                }
                if (host.startsWith("0.") || host.startsWith("127.") || "255.255.255.255".equals(host)) {
                    throw new JSONException("Invalid LAN address");
                }
                addresses.add(host);
            }
            return new Address(java.util.Collections.unmodifiableList(addresses), port, pin, ticket, fingerprint);
        }
    }

    static SSLContext pinnedTLS(byte[] fingerprint) throws Exception {
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("Unexpected client certificate");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing Mac certificate");
                try {
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (MessageDigest.isEqual(fingerprint, actual)) return;
                } catch (Exception unreadable) { throw new CertificateException(unreadable); }
                throw new CertificateException("Mac certificate does not match its QR code");
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        return tls;
    }

    private Network wifi() {
        var manager = getSystemService(ConnectivityManager.class);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return network;
        }
        return null;
    }

    private final class Session implements Runnable, PeerSync.Listener {
        private final Thread worker = new Thread(this, "kareoke-device-transfer");
        private final Address address;
        private final String client = UUID.randomUUID().toString();
        private volatile boolean closed;
        private Socket socket;
        private boolean connected;
        private boolean requested;
        private boolean busy;
        private boolean disconnectRequested;
        private String resume;

        Session(Address address) { this.address = address; }

        synchronized boolean requestPush() {
            if (!connected || requested || busy || closed || disconnectRequested) return false;
            requested = true;
            return true;
        }

        synchronized boolean requestDisconnect() {
            if (!connected || busy || requested || closed) return false;
            disconnectRequested = true;
            return true;
        }

        @Override public synchronized void closedByMac() { disconnectRequested = true; }

        @Override public synchronized boolean shouldDisconnect() { return disconnectRequested; }

        @Override public synchronized boolean takePush() {
            if (!requested || disconnectRequested) return false;
            requested = false;
            busy = true;
            return true;
        }

        @Override public void transferring(boolean sending, String title) {
            synchronized (this) { busy = true; }
            String message = LocaleUtil.localized(DevicePairing.this)
                    .getString(sending ? R.string.device_pairing_sending : R.string.device_pairing_receiving);
            publish(Phase.CONNECTED, true, title.isEmpty() ? message : message + " · " + title);
        }

        @Override public void finished(boolean sending, int count, int skipped, int failed) {
            final boolean queued;
            synchronized (this) { busy = false; queued = requested; }
            Context lctx = LocaleUtil.localized(DevicePairing.this);
            String message = lctx.getString(
                    sending ? R.string.device_pairing_sent_summary : R.string.device_pairing_received_summary,
                    count, skipped);
            if (failed != 0) message += lctx.getString(R.string.device_pairing_failed_suffix, failed);
            publish(Phase.CONNECTED, queued, message);
        }

        @Override public void libraryChanged() {
            main.post(() -> {
                for (Runnable observer : new ArrayList<>(libraryObservers)) observer.run();
            });
        }

        @Override public void run() {
            try {
                SSLContext tls = pinnedTLS(address.fingerprint());
                String preferred = null;
                while (!closed) {
                    Network network = wifi();
                    if (network != null) {
                        List<String> hosts = new ArrayList<>(address.hosts());
                        if (preferred != null && hosts.remove(preferred)) hosts.add(0, preferred);
                        for (String host : hosts) {
                            if (closed || shouldDisconnect()) break;
                            try { exchange(tls, network, host); }
                            catch (Rejected rejected) {
                                end(LocaleUtil.localized(DevicePairing.this).getString(R.string.device_pairing_ended_rescan));
                                return;
                            }
                            catch (Exception interrupted) {
                                if (closed || shouldDisconnect()) break;
                                if (resume != null && wasConnected()) {
                                    preferred = host;
                                    publish(Phase.RECONNECTING, false, "");
                                    break;
                                }
                            }
                        }
                    }
                    if (shouldDisconnect()) { end(""); return; }
                    if (resume != null) publish(Phase.RECONNECTING, false, "");
                    else if (network == null) {
                        publish(Phase.CONNECTING, false,
                                LocaleUtil.localized(DevicePairing.this).getString(R.string.device_pairing_same_wifi));
                    }
                    Thread.sleep(2_000);
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (Exception unavailable) {
                end(LocaleUtil.localized(DevicePairing.this).getString(R.string.device_pairing_failed_rescan));
            }
        }

        private void exchange(SSLContext tls, Network wifi, String host) throws Exception {
            try (Socket transport = wifi.getSocketFactory().createSocket()) {
                synchronized (this) {
                    if (closed) return;
                    socket = transport;
                }
                transport.connect(new InetSocketAddress(host, address.port()), 3_000);
                transport.setSoTimeout(8_000);
                transport.setKeepAlive(true);
                try (SSLSocket peer = (SSLSocket) tls.getSocketFactory().createSocket(transport, host, address.port(), true)) {
                    peer.setEnabledProtocols(java.util.Arrays.stream(peer.getSupportedProtocols())
                            .filter(value -> value.equals("TLSv1.2") || value.equals("TLSv1.3")).toArray(String[]::new));
                    peer.startHandshake();
                    var input = new DataInputStream(peer.getInputStream());
                    var output = new DataOutputStream(peer.getOutputStream());
                    var greeting = new JSONObject().put("action", resume == null ? "pair" : "resume")
                            .put("client", client).put("token", resume == null ? address.ticket() : resume)
                            .put("name", Build.MODEL);
                    byte[] data = greeting.toString().getBytes(StandardCharsets.UTF_8);
                    output.writeInt(data.length);
                    output.write(data);
                    output.flush();
                    int length = input.readInt();
                    if (length < 1 || length > 4096) throw new IOException("Invalid Mac greeting");
                    byte[] bytes = new byte[length];
                    input.readFully(bytes);
                    var reply = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                    if ("rejected".equals(reply.optString("status"))) throw new Rejected();
                    if (!"connected".equals(reply.optString("status"))) throw new IOException("Invalid Mac status");
                    if (resume == null) {
                        String token = reply.getString("token");
                        if (Base64.decode(token, BASE64).length != 32) throw new IOException("Invalid resume token");
                        resume = token;
                    }
                    synchronized (this) { connected = true; }
                    publish(Phase.CONNECTED, false, "");
                    peer.setSoTimeout(60_000);
                    new PeerSync(DevicePairing.this).run(input, output, address.fingerprintID(), this);
                }
            } finally {
                synchronized (this) { socket = null; }
            }
        }

        private synchronized boolean wasConnected() {
            boolean wasConnected = connected;
            connected = false;
            requested = false;
            busy = false;
            return wasConnected;
        }

        private void publish(Phase phase, boolean busy, String message) {
            main.post(() -> {
                if (active != DevicePairing.this || session != this || closed) return;
                if (state.phase() != phase) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(phase));
                if (state.phase() != phase || state.busy() != busy || !state.message().equals(message)) {
                    setState(new State(phase, busy, message));
                }
            });
        }

        private void end(String message) {
            main.post(() -> {
                if (active != DevicePairing.this || session != this || closed) return;
                setState(new State(Phase.IDLE, false, message));
                stopSelf();
            });
        }

        synchronized void close() {
            closed = true;
            if (socket != null) {
                try { socket.close(); } catch (IOException ignored) {}
            }
            worker.interrupt();
        }
    }

    private static final class Rejected extends IOException {}
}

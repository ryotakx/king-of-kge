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
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
    private static final String EXTRA_PIN = "pin";
    private static final String BONJOUR_TYPE = "_kareoke-sync._tcp.";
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
        String trimmed = code == null ? "" : code.trim();
        if (!trimmed.startsWith("K2.")) {
            startWithPin(context, trimmed);
            return;
        }
        try {
            Address.read(trimmed);
            ContextCompat.startForegroundService(context, new Intent(context, DevicePairing.class).putExtra(EXTRA_QR, trimmed));
        } catch (Exception invalid) {
            if (active == null) {
                setState(new State(Phase.IDLE, false,
                        LocaleUtil.localized(context).getString(R.string.device_pairing_failed_rescan)));
            }
        }
    }

    static void startWithPin(Context context, String rawInput) {
        String trimmed = rawInput == null ? "" : rawInput.trim();
        if (trimmed.startsWith("K2.")) {
            start(context, trimmed);
            return;
        }
        String digits = trimmed.replaceAll("[^0-9]", "");
        boolean onlyPinChars = !trimmed.isEmpty();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (!Character.isDigit(c) && !Character.isWhitespace(c) && c != '-') {
                onlyPinChars = false;
                break;
            }
        }
        if (!onlyPinChars || digits.length() != 6) {
            if (active == null) {
                setState(new State(Phase.IDLE, false,
                        LocaleUtil.localized(context).getString(R.string.device_pairing_pin_invalid)));
            }
            return;
        }
        ContextCompat.startForegroundService(context, new Intent(context, DevicePairing.class).putExtra(EXTRA_PIN, digits));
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
        String pin = intent == null ? null : intent.getStringExtra(EXTRA_PIN);
        Address address = null;
        String validPin = null;
        if (code != null) {
            try {
                address = Address.read(code);
            } catch (Exception invalid) {
                if (session == null) {
                    ensureForeground(Phase.CONNECTING);
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf(startId);
                }
                return START_NOT_STICKY;
            }
        } else if (pin != null && pin.length() == 6 && pin.chars().allMatch(Character::isDigit)) {
            validPin = pin;
        } else {
            if (session == null) {
                ensureForeground(Phase.CONNECTING);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf(startId);
            }
            return START_NOT_STICKY;
        }
        ensureForeground(Phase.CONNECTING);
        active = this;
        Context lctx = LocaleUtil.localized(this);
        if (session != null) session.close();
        session = new Session(address, validPin);
        setState(new State(Phase.CONNECTING, false,
                validPin != null ? lctx.getString(R.string.device_pairing_searching_mac) : ""));
        session.worker.start();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        Context lctx = LocaleUtil.localized(this);
        if (session != null) session.close();
        if (active == this) {
            active = null;
            if (state.phase() != Phase.IDLE) setState(new State(Phase.IDLE, false, ""));
        }
        super.onDestroy();
    }

    private void ensureForeground(Phase phase) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        Context lctx = LocaleUtil.localized(this);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, lctx.getString(R.string.device_pairing_title), NotificationManager.IMPORTANCE_LOW));
        Notification notification = notification(phase);
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION, notification);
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

    record Address(List<String> hosts, int port, byte[] fingerprint, String ticket, String fingerprintID, boolean isPin) {
        Address(List<String> hosts, int port, byte[] fingerprint, String ticket, String fingerprintID) {
            this(hosts, port, fingerprint, ticket, fingerprintID, false);
        }

        static Address read(String code) throws JSONException {
            if (code == null || !code.startsWith("K2.") || code.length() > 1024) {
                throw new JSONException("Invalid QR code");
            }
            JSONObject value = new JSONObject(new String(Base64.decode(code.substring(3), BASE64), StandardCharsets.UTF_8));
            JSONArray hosts = value.getJSONArray("h");
            int port = value.getInt("p");
            String fingerprint = value.getString("f");
            String ticket = value.getString("t");
            if (Base64.decode(ticket, BASE64).length != 24) {
                throw new JSONException("Invalid QR fields");
            }
            List<String> rawHosts = new ArrayList<>();
            for (int i = 0; i < hosts.length(); i++) {
                rawHosts.add(hosts.getString(i));
            }
            byte[] pin = Base64.decode(fingerprint, BASE64);
            List<String> addresses = validateHostsAndPort(rawHosts, port, pin);
            return new Address(addresses, port, pin, ticket, fingerprint, false);
        }

        static Address fromBonjour(String hostsCSV, String portStr, String fingerprintB64, String pin) throws JSONException {
            if (pin == null || pin.length() != 6 || !pin.chars().allMatch(Character::isDigit)) {
                throw new JSONException("Invalid pairing PIN");
            }
            if (hostsCSV == null || portStr == null || fingerprintB64 == null) {
                throw new JSONException("Missing Bonjour fields");
            }
            final int port;
            try {
                port = Integer.parseInt(portStr.trim());
            } catch (NumberFormatException invalid) {
                throw new JSONException("Invalid port");
            }
            List<String> rawHosts = new ArrayList<>();
            for (String item : hostsCSV.split(",")) {
                String host = item.trim();
                if (!host.isEmpty()) rawHosts.add(host);
            }
            final byte[] fp;
            try {
                fp = Base64.decode(fingerprintB64, BASE64);
            } catch (IllegalArgumentException invalid) {
                throw new JSONException("Invalid fingerprint");
            }
            List<String> addresses = validateHostsAndPort(rawHosts, port, fp);
            return new Address(addresses, port, fp, pin, fingerprintB64, true);
        }

        static boolean isPrivateLanIpv4(String host) {
            if (host == null || !host.matches("([0-9]{1,3}\\.){3}[0-9]{1,3}")) return false;
            String[] parts = host.split("\\.");
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            int c = Integer.parseInt(parts[2]);
            int d = Integer.parseInt(parts[3]);
            if (a > 255 || b > 255 || c > 255 || d > 255) return false;
            if (a == 10) return true;
            if (a == 172 && b >= 16 && b <= 31) return true;
            return a == 192 && b == 168;
        }

        private static List<String> validateHostsAndPort(List<String> rawHosts, int port, byte[] fp) throws JSONException {
            if (rawHosts.isEmpty() || rawHosts.size() > 6 || port < 1 || port > 65535 || fp == null || fp.length != 32) {
                throw new JSONException("Invalid QR fields");
            }
            List<String> addresses = new ArrayList<>();
            for (String host : rawHosts) {
                if (!isPrivateLanIpv4(host)) {
                    throw new JSONException("Invalid LAN address");
                }
                addresses.add(host);
            }
            return Collections.unmodifiableList(addresses);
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
        private final Address qrAddress;
        private final String pin;
        private final String client = UUID.randomUUID().toString();
        private volatile boolean closed;
        private Socket socket;
        private boolean connected;
        private boolean requested;
        private boolean busy;
        private boolean disconnectRequested;
        private String resume;
        private Address lockedAddress;

        Session(Address qrAddress, String pin) {
            this.qrAddress = qrAddress;
            this.pin = pin;
            this.lockedAddress = qrAddress;
        }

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
                List<Address> discovered = null;
                if (qrAddress == null && pin != null) {
                    while (!closed && !shouldDisconnect()) {
                        if (wifi() != null) break;
                        publish(Phase.CONNECTING, false,
                                LocaleUtil.localized(DevicePairing.this).getString(R.string.device_pairing_same_wifi));
                        Thread.sleep(2_000);
                    }
                    if (closed || shouldDisconnect()) { end(""); return; }
                    publish(Phase.CONNECTING, false,
                            LocaleUtil.localized(DevicePairing.this).getString(R.string.device_pairing_searching_mac));
                    discovered = discoverViaNsd(pin);
                    if (closed || shouldDisconnect()) { end(""); return; }
                    if (discovered.isEmpty()) {
                        end(LocaleUtil.localized(DevicePairing.this).getString(R.string.device_pairing_mac_not_found));
                        return;
                    }
                }
                String preferred = null;
                while (!closed) {
                    Network network = wifi();
                    boolean anyRejected = false;
                    if (network != null) {
                        List<Address> candidates = lockedAddress != null
                                ? Collections.singletonList(lockedAddress)
                                : (discovered != null ? discovered : Collections.emptyList());
                        for (Address candidate : candidates) {
                            if (closed || shouldDisconnect()) break;
                            SSLContext tls = pinnedTLS(candidate.fingerprint());
                            List<String> hosts = new ArrayList<>(candidate.hosts());
                            if (lockedAddress != null && preferred != null && hosts.remove(preferred)) {
                                hosts.add(0, preferred);
                            }
                            boolean candidateRejected = false;
                            for (String host : hosts) {
                                if (closed || shouldDisconnect() || candidateRejected) break;
                                try {
                                    exchange(tls, network, candidate, host);
                                    anyRejected = false;
                                } catch (Rejected rejected) {
                                    candidateRejected = true;
                                    anyRejected = true;
                                } catch (Exception interrupted) {
                                    if (closed || shouldDisconnect()) break;
                                    if (resume != null && wasConnected()) {
                                        preferred = host;
                                        publish(Phase.RECONNECTING, false, "");
                                        break;
                                    }
                                }
                            }
                            if (resume != null) break;
                        }
                    }
                    if (anyRejected && resume == null) {
                        int errRes = (resume == null && pin != null)
                                ? R.string.device_pairing_pin_wrong
                                : R.string.device_pairing_ended_rescan;
                        end(LocaleUtil.localized(DevicePairing.this).getString(errRes));
                        return;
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

        @SuppressWarnings("deprecation")
        private List<Address> discoverViaNsd(String pinCode) throws InterruptedException {
            NsdManager nsdManager = (NsdManager) getApplicationContext().getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return Collections.emptyList();

            WifiManager.MulticastLock multicastLock = null;
            try {
                WifiManager wifiManager = getApplicationContext().getSystemService(WifiManager.class);
                if (wifiManager != null) {
                    multicastLock = wifiManager.createMulticastLock("kareoke-nsd");
                    multicastLock.setReferenceCounted(false);
                    multicastLock.acquire();
                }
            } catch (Throwable ignored) {}

            final Object lock = new Object();
            final Map<String, Address> found = new LinkedHashMap<>();
            final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
            final boolean[] resolving = {false};
            final boolean[] finished = {false};
            final boolean[] graceScheduled = {false};
            final CountDownLatch done = new CountDownLatch(1);
            final Handler graceHandler = new Handler(Looper.getMainLooper());
            final Runnable complete = () -> {
                synchronized (lock) {
                    if (finished[0]) return;
                    finished[0] = true;
                }
                done.countDown();
            };

            final Runnable[] resolveNext = new Runnable[1];
            resolveNext[0] = () -> {
                final NsdServiceInfo next;
                synchronized (lock) {
                    if (finished[0] || resolving[0] || resolveQueue.isEmpty()) return;
                    resolving[0] = true;
                    next = resolveQueue.removeFirst();
                }
                try {
                    nsdManager.resolveService(next, new NsdManager.ResolveListener() {
                        @Override public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                            synchronized (lock) { resolving[0] = false; }
                            resolveNext[0].run();
                        }

                        @Override public void onServiceResolved(NsdServiceInfo info) {
                            try {
                                Map<String, byte[]> attrs = info.getAttributes();
                                byte[] fBytes = attrs.get("f");
                                byte[] hBytes = attrs.get("h");
                                byte[] pBytes = attrs.get("p");
                                if (fBytes != null && hBytes != null && pBytes != null) {
                                    String f = new String(fBytes, StandardCharsets.UTF_8);
                                    String h = new String(hBytes, StandardCharsets.UTF_8);
                                    String p = new String(pBytes, StandardCharsets.UTF_8);
                                    Address addr = Address.fromBonjour(h, p, f, pinCode);
                                    boolean scheduleGrace = false;
                                    synchronized (lock) {
                                        found.put(addr.fingerprintID(), addr);
                                        if (!graceScheduled[0] && !finished[0]) {
                                            graceScheduled[0] = true;
                                            scheduleGrace = true;
                                        }
                                    }
                                    if (scheduleGrace) {
                                        graceHandler.postDelayed(complete, 350L);
                                    }
                                }
                            } catch (Exception ignored) {
                            } finally {
                                synchronized (lock) { resolving[0] = false; }
                                resolveNext[0].run();
                            }
                        }
                    });
                } catch (Exception ignored) {
                    synchronized (lock) { resolving[0] = false; }
                    resolveNext[0].run();
                }
            };

            NsdManager.DiscoveryListener discoveryListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) {}
                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) { complete.run(); }
                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
                @Override public void onDiscoveryStopped(String serviceType) {}
                @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}
                @Override public void onServiceFound(NsdServiceInfo serviceInfo) {
                    synchronized (lock) {
                        if (finished[0]) return;
                        resolveQueue.addLast(serviceInfo);
                    }
                    resolveNext[0].run();
                }
            };

            try {
                nsdManager.discoverServices(BONJOUR_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
                long deadline = System.currentTimeMillis() + 5_000L;
                while (!closed && !shouldDisconnect()) {
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) break;
                    if (done.await(Math.min(remaining, 250L), TimeUnit.MILLISECONDS)) break;
                }
            } catch (Exception ignored) {
            } finally {
                complete.run();
                graceHandler.removeCallbacks(complete);
                try { nsdManager.stopServiceDiscovery(discoveryListener); } catch (Exception ignored) {}
                if (multicastLock != null && multicastLock.isHeld()) {
                    try { multicastLock.release(); } catch (Throwable ignored) {}
                }
            }
            synchronized (lock) {
                return new ArrayList<>(found.values());
            }
        }

        private void exchange(SSLContext tls, Network wifi, Address candidate, String host) throws Exception {
            try (Socket transport = wifi.getSocketFactory().createSocket()) {
                synchronized (this) {
                    if (closed) return;
                    socket = transport;
                }
                transport.connect(new InetSocketAddress(host, candidate.port()), 3_000);
                transport.setSoTimeout(8_000);
                transport.setKeepAlive(true);
                try (SSLSocket peer = (SSLSocket) tls.getSocketFactory().createSocket(transport, host, candidate.port(), true)) {
                    peer.setEnabledProtocols(java.util.Arrays.stream(peer.getSupportedProtocols())
                            .filter(value -> value.equals("TLSv1.2") || value.equals("TLSv1.3")).toArray(String[]::new));
                    peer.startHandshake();
                    var input = new DataInputStream(peer.getInputStream());
                    var output = new DataOutputStream(peer.getOutputStream());
                    String action = resume == null ? (candidate.isPin() ? "pair_pin" : "pair") : "resume";
                    var greeting = new JSONObject().put("action", action)
                            .put("client", client).put("token", resume == null ? candidate.ticket() : resume)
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
                        lockedAddress = candidate;
                    }
                    synchronized (this) { connected = true; }
                    publish(Phase.CONNECTED, false, "");
                    peer.setSoTimeout(60_000);
                    new PeerSync(DevicePairing.this).run(input, output, candidate.fingerprintID(), this);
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

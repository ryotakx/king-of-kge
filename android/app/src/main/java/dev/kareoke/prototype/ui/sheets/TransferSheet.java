package dev.kareoke.prototype.ui.sheets;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.LibraryRepository;
import dev.kareoke.prototype.PhoneTransferServer;
import dev.kareoke.prototype.R;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;

/**
 * Morandi bottom sheet hosting the temporary Wi-Fi / USB computer import server.
 */
public final class TransferSheet {
    public interface Listener {
        void onLibraryChanged();
    }

    private final Context context;
    private final ThemePalette palette;
    private final LibraryRepository library;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final LinearLayout statusBadge;
    private final View statusDot;
    private final TextView statusBadgeText;
    private final TextView statusText;
    private final TextView urlText;
    private final Button copyBtn;
    private final Button wifiBtn;
    private final TextView progressView;
    private final TextView logView;
    private final ScrollView logScroll;
    private BottomSheetDialog dialog;

    private final StringBuilder history = new StringBuilder();
    private PhoneTransferServer server;
    private ConnectivityManager.NetworkCallback networkCallback;
    private long generation = 0L;
    private boolean waitingForWifiSettings = false;
    private boolean libraryChanged = false;

    private TransferSheet(Context context, ThemePalette palette,
                          LibraryRepository library, Listener listener) {
        this.context = context;
        this.palette = palette;
        this.library = library;
        this.listener = listener;

        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);

        // Header with clear status capsule (dot + label)
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(context, 12));

        TextView title = new TextView(context);
        title.setText(R.string.transfer_sheet_title);
        title.setTextSize(19);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setTextColor(palette.ink);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        statusBadge = new LinearLayout(context);
        statusBadge.setOrientation(LinearLayout.HORIZONTAL);
        statusBadge.setGravity(Gravity.CENTER_VERTICAL);
        statusBadge.setPadding(UiUtil.dp(context, 10), UiUtil.dp(context, 5),
                UiUtil.dp(context, 10), UiUtil.dp(context, 5));

        statusDot = new View(context);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                UiUtil.dp(context, 7), UiUtil.dp(context, 7));
        dotLp.setMarginEnd(UiUtil.dp(context, 6));
        statusBadge.addView(statusDot, dotLp);

        statusBadgeText = new TextView(context);
        statusBadgeText.setTextSize(12);
        statusBadgeText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        statusBadge.addView(statusBadgeText);
        setBadge(R.string.transfer_badge_starting, palette.surfaceVariant, palette.inkSecondary, palette.inkMuted);
        header.addView(statusBadge);
        body.addView(header);

        // Address card
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiUtil.rounded(context, palette.surfaceVariant, 20f));
        card.setPadding(UiUtil.dp(context, 16), UiUtil.dp(context, 14),
                UiUtil.dp(context, 16), UiUtil.dp(context, 14));

        statusText = new TextView(context);
        statusText.setText(R.string.transfer_status_preparing);
        statusText.setTextSize(13.5f);
        statusText.setTextColor(palette.inkSecondary);
        statusText.setLineSpacing(UiUtil.dpf(context, 2f), 1f);
        card.addView(statusText);

        urlText = new TextView(context);
        urlText.setTextSize(18);
        urlText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        urlText.setTextColor(palette.primary);
        urlText.setPadding(0, UiUtil.dp(context, 10), 0, UiUtil.dp(context, 10));
        urlText.setTextIsSelectable(true);
        urlText.setVisibility(View.GONE);
        card.addView(urlText);

        copyBtn = new Button(context);
        copyBtn.setText(R.string.transfer_copy_url);
        copyBtn.setAllCaps(false);
        copyBtn.setTextSize(14);
        copyBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        copyBtn.setStateListAnimator(null);
        copyBtn.setMinHeight(UiUtil.dp(context, 44));
        copyBtn.setTextColor(palette.onPrimary);
        copyBtn.setBackground(UiUtil.rippleRounded(context, palette.primary, palette.ripple, 22f));
        copyBtn.setEnabled(false);
        copyBtn.setOnClickListener(v -> {
            if (server == null || server.url() == null) return;
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.transfer_url_label), server.url()));
                Toast.makeText(context, R.string.transfer_url_copied, Toast.LENGTH_SHORT).show();
            }
        });
        UiUtil.attachSpringPress(copyBtn);
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(-1, -2);
        copyLp.topMargin = UiUtil.dp(context, 4);
        card.addView(copyBtn, copyLp);

        wifiBtn = new Button(context);
        wifiBtn.setText(R.string.transfer_open_wifi);
        wifiBtn.setAllCaps(false);
        wifiBtn.setTextSize(14);
        wifiBtn.setStateListAnimator(null);
        wifiBtn.setMinHeight(UiUtil.dp(context, 44));
        wifiBtn.setTextColor(palette.ink);
        wifiBtn.setBackground(UiUtil.rippleRounded(context, palette.surface, palette.ripple, 22f));
        wifiBtn.setVisibility(View.GONE);
        wifiBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Settings.ACTION_WIFI_SETTINGS);
            if (intent.resolveActivity(context.getPackageManager()) != null) {
                waitingForWifiSettings = true;
                context.startActivity(intent);
            } else {
                Toast.makeText(context, R.string.transfer_open_wifi_hint, Toast.LENGTH_LONG).show();
            }
        });
        LinearLayout.LayoutParams wifiLp = new LinearLayout.LayoutParams(-1, -2);
        wifiLp.topMargin = UiUtil.dp(context, 8);
        card.addView(wifiBtn, wifiLp);

        body.addView(card);

        // Progress + log card
        progressView = new TextView(context);
        progressView.setText(R.string.transfer_waiting_upload);
        progressView.setTextSize(13.5f);
        progressView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        progressView.setTextColor(palette.ink);
        progressView.setPadding(UiUtil.dp(context, 4), UiUtil.dp(context, 14),
                UiUtil.dp(context, 4), UiUtil.dp(context, 6));
        body.addView(progressView);

        logScroll = new ScrollView(context);
        logScroll.setBackground(UiUtil.roundedStroke(
                context, palette.surfaceVariant, palette.outlineSubtle, 1f, 16f));
        logScroll.setPadding(UiUtil.dp(context, 14), UiUtil.dp(context, 10),
                UiUtil.dp(context, 14), UiUtil.dp(context, 10));
        logView = new TextView(context);
        logView.setText(R.string.transfer_log_placeholder);
        logView.setTextSize(13);
        logView.setTextColor(palette.inkSecondary);
        logView.setTextIsSelectable(true);
        logScroll.addView(logView);
        body.addView(logScroll, new LinearLayout.LayoutParams(-1, UiUtil.dp(context, 140)));

        Button doneBtn = new Button(context);
        doneBtn.setText(R.string.transfer_done_close);
        doneBtn.setAllCaps(false);
        doneBtn.setTextSize(14);
        doneBtn.setStateListAnimator(null);
        doneBtn.setMinHeight(UiUtil.dp(context, 46));
        doneBtn.setTextColor(palette.ink);
        doneBtn.setBackground(UiUtil.rippleRounded(context, palette.surfaceVariant, palette.ripple, 23f));
        doneBtn.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(-1, -2);
        doneLp.topMargin = UiUtil.dp(context, 14);
        body.addView(doneBtn, doneLp);

        dialog = BottomSheetHelper.create(context, palette, body, 0.45f);
        dialog.setOnDismissListener(d -> {
            waitingForWifiSettings = false;
            unregisterNetworkCallback();
            stopServer();
            if (libraryChanged) {
                libraryChanged = false;
                listener.onLibraryChanged();
            }
        });
    }

    public static TransferSheet show(Context context, ThemePalette palette,
                                     LibraryRepository library, Listener listener) {
        TransferSheet sheet = new TransferSheet(context, palette, library, listener);
        sheet.dialog.show();
        sheet.registerNetworkCallback();
        sheet.startServer();
        return sheet;
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void onResume() {
        if (waitingForWifiSettings && dialog.isShowing()) {
            waitingForWifiSettings = false;
            startServer();
        }
    }

    public void dismiss() {
        if (dialog.isShowing()) dialog.dismiss();
        else {
            unregisterNetworkCallback();
            stopServer();
        }
    }

    private void setBadge(int textRes, int bg, int fg, int dot) {
        statusBadge.setBackground(UiUtil.rounded(context, bg, 14f));
        statusDot.setBackground(UiUtil.rounded(context, dot, 3.5f));
        statusBadgeText.setText(textRes);
        statusBadgeText.setTextColor(fg);
    }

    private void registerNetworkCallback() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null || networkCallback != null) return;
        ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                main.post(() -> {
                    if (networkCallback == this && server == null && dialog.isShowing()) {
                        startServer();
                    }
                });
            }
        };
        try {
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb);
            networkCallback = cb;
        } catch (RuntimeException error) {
            Log.w("KareokeImport", "Cannot watch Wi-Fi changes", error);
        }
    }

    private void unregisterNetworkCallback() {
        ConnectivityManager.NetworkCallback cb = networkCallback;
        networkCallback = null;
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null && cb != null) {
            try { cm.unregisterNetworkCallback(cb); } catch (IllegalArgumentException ignored) {}
        }
    }

    private void startServer() {
        if (server != null || !dialog.isShowing()) return;
        final long gen = ++generation;
        try {
            server = new PhoneTransferServer(context, library, (message, finished) ->
                    main.post(() -> {
                        if (gen != generation || server == null || !dialog.isShowing()) return;
                        if (finished) {
                            libraryChanged = true;
                            if (history.length() > 0) history.append("\n");
                            history.append(message.trim()).append("\n");
                            logView.setText(history.toString());
                            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                            progressView.setText(R.string.transfer_processed_next);
                        } else if (message.startsWith(context.getString(R.string.server_uploading))) {
                            progressView.setText(R.string.transfer_receiving);
                        } else {
                            progressView.setText(message);
                        }
                    }));
            String wifiUrl = server.url();
            setBadge(R.string.transfer_badge_running, palette.surfaceAccentTint, palette.primary, palette.primary);
            if (wifiUrl == null) {
                statusText.setText(R.string.transfer_status_usb);
                urlText.setVisibility(View.GONE);
                copyBtn.setVisibility(View.GONE);
                wifiBtn.setVisibility(View.VISIBLE);
            } else {
                statusText.setText(R.string.transfer_status_wifi_url);
                urlText.setText(wifiUrl);
                urlText.setVisibility(View.VISIBLE);
                copyBtn.setVisibility(View.VISIBLE);
                copyBtn.setEnabled(true);
                wifiBtn.setVisibility(View.GONE);
            }
            progressView.setText(R.string.transfer_waiting_upload);
        } catch (PhoneTransferServer.WifiUnavailableException e) {
            WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            boolean enabled = wifi != null && wifi.isWifiEnabled();
            setBadge(R.string.transfer_badge_offline, palette.surfaceVariant, palette.inkSecondary, palette.inkMuted);
            statusText.setText(enabled ? R.string.transfer_status_connect_wifi : R.string.transfer_status_enable_wifi);
            urlText.setVisibility(View.GONE);
            copyBtn.setEnabled(false);
            copyBtn.setVisibility(View.GONE);
            wifiBtn.setVisibility(View.VISIBLE);
            progressView.setText(R.string.transfer_waiting_wifi);
        } catch (Exception e) {
            String msg = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            setBadge(R.string.transfer_badge_error, palette.dangerTint, palette.danger, palette.danger);
            statusText.setText(context.getString(R.string.transfer_status_error, msg));
            urlText.setVisibility(View.GONE);
            copyBtn.setEnabled(false);
            progressView.setText(R.string.transfer_retry_hint);
        }
    }

    private void stopServer() {
        ++generation;
        PhoneTransferServer s = server;
        server = null;
        if (s != null) s.close();
    }
}

package dev.kareoke.prototype;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import java.util.function.Consumer;

/**
 * Morandi bottom sheet for QR-code Mac pairing and manual full-library transfer.
 */
final class DevicePairingDialog {
    private DevicePairingDialog() {}

    static BottomSheetDialog show(AppCompatActivity activity, ThemePalette palette, Runnable scan) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        // Header: title + status capsule
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(activity, 14));

        TextView titleView = new TextView(activity);
        titleView.setText(R.string.device_pairing_title);
        titleView.setTextSize(19);
        titleView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titleView.setTextColor(palette.ink);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout badge = new LinearLayout(activity);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(UiUtil.dp(activity, 10), UiUtil.dp(activity, 5),
                UiUtil.dp(activity, 10), UiUtil.dp(activity, 5));

        View badgeDot = new View(activity);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                UiUtil.dp(activity, 7), UiUtil.dp(activity, 7));
        dotLp.setMarginEnd(UiUtil.dp(activity, 6));
        badge.addView(badgeDot, dotLp);

        TextView badgeText = new TextView(activity);
        badgeText.setTextSize(12);
        badgeText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        badge.addView(badgeText);
        header.addView(badge);
        body.addView(header);

        // Status card
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiUtil.rounded(activity, palette.surfaceVariant, 20f));
        card.setPadding(UiUtil.dp(activity, 16), UiUtil.dp(activity, 14),
                UiUtil.dp(activity, 16), UiUtil.dp(activity, 14));

        TextView status = new TextView(activity);
        status.setTextSize(15.5f);
        status.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        status.setTextColor(palette.ink);
        card.addView(status);

        TextView detail = new TextView(activity);
        detail.setTextSize(13.5f);
        detail.setTextColor(palette.inkSecondary);
        detail.setLineSpacing(UiUtil.dpf(activity, 2f), 1f);
        detail.setPadding(0, UiUtil.dp(activity, 6), 0, 0);
        card.addView(detail);
        body.addView(card);

        // Primary CTA: Scan QR or Send Library
        Button primaryBtn = new Button(activity);
        primaryBtn.setAllCaps(false);
        primaryBtn.setTextSize(15);
        primaryBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        primaryBtn.setStateListAnimator(null);
        primaryBtn.setMinHeight(UiUtil.dp(activity, 48));
        primaryBtn.setTextColor(palette.onPrimary);
        primaryBtn.setBackground(UiUtil.rippleRounded(activity, palette.primary, palette.ripple, 24f));
        UiUtil.attachSpringPress(primaryBtn);
        LinearLayout.LayoutParams primaryLp = new LinearLayout.LayoutParams(-1, -2);
        primaryLp.topMargin = UiUtil.dp(activity, 14);
        body.addView(primaryBtn, primaryLp);

        // Secondary action: Disconnect (when paired)
        Button disconnectBtn = new Button(activity);
        disconnectBtn.setText(R.string.device_pairing_disconnect);
        disconnectBtn.setAllCaps(false);
        disconnectBtn.setTextSize(14);
        disconnectBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        disconnectBtn.setStateListAnimator(null);
        disconnectBtn.setMinHeight(UiUtil.dp(activity, 44));
        disconnectBtn.setTextColor(palette.danger);
        disconnectBtn.setBackground(UiUtil.rippleRounded(activity, palette.dangerTint, palette.ripple, 22f));
        disconnectBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            DevicePairing.disconnect();
        });
        UiUtil.attachSpringPress(disconnectBtn);
        LinearLayout.LayoutParams discLp = new LinearLayout.LayoutParams(-1, -2);
        discLp.topMargin = UiUtil.dp(activity, 8);
        body.addView(disconnectBtn, discLp);

        // Close button
        Button closeBtn = new Button(activity);
        closeBtn.setText(R.string.action_close);
        closeBtn.setAllCaps(false);
        closeBtn.setTextSize(14);
        closeBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        closeBtn.setStateListAnimator(null);
        closeBtn.setMinHeight(UiUtil.dp(activity, 44));
        closeBtn.setTextColor(palette.ink);
        closeBtn.setBackground(UiUtil.rippleRounded(activity, palette.surfaceVariant, palette.ripple, 22f));
        UiUtil.attachSpringPress(closeBtn);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(-1, -2);
        closeLp.topMargin = UiUtil.dp(activity, 8);
        body.addView(closeBtn, closeLp);

        BottomSheetDialog sheet = BottomSheetHelper.create(activity, palette, body, 0.42f);
        closeBtn.setOnClickListener(v -> sheet.dismiss());

        Consumer<DevicePairing.State> observer = state -> {
            boolean connected = state.phase() == DevicePairing.Phase.CONNECTED;
            boolean idle = state.phase() == DevicePairing.Phase.IDLE;
            boolean connecting = state.phase() == DevicePairing.Phase.CONNECTING;

            int statusRes = switch (state.phase()) {
                case CONNECTED -> R.string.device_pairing_status_connected;
                case CONNECTING -> R.string.device_pairing_status_connecting;
                case RECONNECTING -> R.string.device_pairing_status_reconnecting;
                case IDLE -> R.string.device_pairing_status_idle;
            };
            status.setText(statusRes);

            int badgeRes = switch (state.phase()) {
                case CONNECTED -> R.string.device_pairing_badge_connected;
                case CONNECTING -> R.string.device_pairing_badge_connecting;
                case RECONNECTING -> R.string.device_pairing_badge_reconnecting;
                case IDLE -> R.string.device_pairing_badge_idle;
            };
            int badgeBg = connected ? palette.surfaceAccentTint : palette.surfaceVariant;
            int badgeFg = connected ? palette.primary : palette.inkSecondary;
            int dotColor = connected ? palette.primary : palette.inkMuted;
            badge.setBackground(UiUtil.rounded(activity, badgeBg, 14f));
            badgeDot.setBackground(UiUtil.rounded(activity, dotColor, 3.5f));
            badgeText.setText(badgeRes);
            badgeText.setTextColor(badgeFg);

            String message = state.message();
            if (message.isEmpty()) {
                if (idle) message = activity.getString(R.string.device_pairing_desc_idle);
                else if (connected) message = activity.getString(R.string.device_pairing_desc_connected);
                else if (!connecting) message = activity.getString(R.string.device_pairing_desc_reconnecting);
            }
            detail.setText(message);
            detail.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);

            primaryBtn.setText(connected ? R.string.device_pairing_send_all : R.string.device_pairing_scan);
            boolean primaryEnabled = !state.busy() && !connecting;
            primaryBtn.setEnabled(primaryEnabled);
            primaryBtn.setAlpha(primaryEnabled ? 1.0f : 0.55f);
            primaryBtn.setOnClickListener(v -> {
                UiUtil.hapticConfirm(v);
                if (connected) DevicePairing.send();
                else scan.run();
            });

            disconnectBtn.setVisibility(idle ? View.GONE : View.VISIBLE);
            disconnectBtn.setEnabled(!state.busy());
            disconnectBtn.setAlpha(state.busy() ? 0.55f : 1.0f);
        };

        sheet.setOnDismissListener(d -> DevicePairing.removeObserver(observer));
        DevicePairing.observe(observer);
        sheet.show();
        return sheet;
    }
}

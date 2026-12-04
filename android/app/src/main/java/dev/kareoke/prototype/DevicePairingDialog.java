package dev.kareoke.prototype;

import android.content.Context;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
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

        // Manual 6-digit PIN row (hidden until user taps toggle button)
        LinearLayout manualRow = new LinearLayout(activity);
        manualRow.setOrientation(LinearLayout.HORIZONTAL);
        manualRow.setGravity(Gravity.CENTER_VERTICAL);
        manualRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams manualLp = new LinearLayout.LayoutParams(-1, -2);
        manualLp.topMargin = UiUtil.dp(activity, 10);

        EditText pinInput = new EditText(activity);
        pinInput.setHint(R.string.device_pairing_manual_placeholder);
        pinInput.setHintTextColor(palette.inkMuted);
        pinInput.setTextColor(palette.ink);
        pinInput.setTextSize(16);
        pinInput.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(10)});
        pinInput.setSingleLine(true);
        pinInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        pinInput.setPadding(UiUtil.dp(activity, 14), UiUtil.dp(activity, 8),
                UiUtil.dp(activity, 14), UiUtil.dp(activity, 8));
        pinInput.setMinHeight(UiUtil.dp(activity, 42));
        pinInput.setBackground(UiUtil.rounded(activity, palette.surfaceVariant, 12f));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, -2, 1f);
        inputLp.setMarginEnd(UiUtil.dp(activity, 8));
        manualRow.addView(pinInput, inputLp);

        Button connectBtn = new Button(activity);
        connectBtn.setText(R.string.device_pairing_manual_connect);
        connectBtn.setAllCaps(false);
        connectBtn.setTextSize(13.5f);
        connectBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        connectBtn.setStateListAnimator(null);
        connectBtn.setMinHeight(UiUtil.dp(activity, 42));
        connectBtn.setPadding(UiUtil.dp(activity, 16), 0, UiUtil.dp(activity, 16), 0);
        connectBtn.setTextColor(palette.primary);
        connectBtn.setBackground(UiUtil.rippleRounded(activity, palette.surfaceAccentTint, palette.ripple, 21f));
        UiUtil.attachSpringPress(connectBtn);
        Runnable submitPin = () -> DevicePairing.startWithPin(activity, pinInput.getText().toString());
        connectBtn.setOnClickListener(v -> {
            UiUtil.hapticConfirm(v);
            submitPin.run();
        });
        pinInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                UiUtil.hapticConfirm(v);
                submitPin.run();
                return true;
            }
            return false;
        });
        manualRow.addView(connectBtn, new LinearLayout.LayoutParams(-2, -2));
        body.addView(manualRow, manualLp);

        // Bottom actions: Close + Enter 6-digit code
        LinearLayout bottomRow = new LinearLayout(activity);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams bottomLp = new LinearLayout.LayoutParams(-1, -2);
        bottomLp.topMargin = UiUtil.dp(activity, 8);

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
        bottomRow.addView(closeBtn, new LinearLayout.LayoutParams(0, -2, 1f));

        Button manualToggleBtn = new Button(activity);
        manualToggleBtn.setText(R.string.device_pairing_manual_input);
        manualToggleBtn.setAllCaps(false);
        manualToggleBtn.setTextSize(13);
        manualToggleBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        manualToggleBtn.setStateListAnimator(null);
        manualToggleBtn.setMinHeight(UiUtil.dp(activity, 44));
        manualToggleBtn.setPadding(UiUtil.dp(activity, 14), 0, UiUtil.dp(activity, 14), 0);
        manualToggleBtn.setTextColor(palette.primary);
        manualToggleBtn.setBackground(UiUtil.rippleRounded(activity, palette.surfaceAccentTint, palette.ripple, 22f));
        UiUtil.attachSpringPress(manualToggleBtn);
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(-2, -2);
        toggleLp.setMarginStart(UiUtil.dp(activity, 8));
        bottomRow.addView(manualToggleBtn, toggleLp);

        manualToggleBtn.setOnClickListener(v -> {
            UiUtil.hapticTick(v);
            manualRow.setVisibility(View.VISIBLE);
            manualToggleBtn.setVisibility(View.GONE);
            pinInput.requestFocus();
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(pinInput, InputMethodManager.SHOW_IMPLICIT);
        });
        body.addView(bottomRow, bottomLp);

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

            if (connected) {
                manualRow.setVisibility(View.GONE);
                pinInput.setText("");
            } else if (!idle) {
                manualRow.setVisibility(View.GONE);
            }
            manualToggleBtn.setVisibility(idle && manualRow.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
            boolean canConnect = !state.busy() && !connecting;
            connectBtn.setEnabled(canConnect);
            connectBtn.setAlpha(canConnect ? 1.0f : 0.55f);
        };

        sheet.setOnDismissListener(d -> DevicePairing.removeObserver(observer));
        DevicePairing.observe(observer);
        sheet.show();
        return sheet;
    }
}

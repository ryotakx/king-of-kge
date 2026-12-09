package dev.kareoke.prototype;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.UiUtil;
import dev.kareoke.prototype.ui.widgets.BottomSheetHelper;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/** Morandi bottom sheet for manual GitHub update checking and direct APK installation. */
final class UpdateDialog {
    private UpdateDialog() {}

    static BottomSheetDialog show(AppCompatActivity activity, ThemePalette palette) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);

        // Header: title + status badge
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, UiUtil.dp(activity, 14));

        TextView titleView = new TextView(activity);
        titleView.setText(R.string.update_title);
        titleView.setTextSize(19);
        titleView.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        titleView.setTextColor(palette.ink);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView badgeText = new TextView(activity);
        badgeText.setTextSize(12);
        badgeText.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        badgeText.setPadding(UiUtil.dp(activity, 10), UiUtil.dp(activity, 5),
                UiUtil.dp(activity, 10), UiUtil.dp(activity, 5));
        header.addView(badgeText);
        body.addView(header);

        // Status card
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiUtil.rounded(activity, palette.surfaceVariant, 20f));
        card.setPadding(UiUtil.dp(activity, 16), UiUtil.dp(activity, 14),
                UiUtil.dp(activity, 16), UiUtil.dp(activity, 14));

        TextView statusTitle = new TextView(activity);
        statusTitle.setTextSize(15.5f);
        statusTitle.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        statusTitle.setTextColor(palette.ink);
        card.addView(statusTitle);

        TextView detailText = new TextView(activity);
        detailText.setTextSize(13);
        detailText.setTextColor(palette.inkSecondary);
        detailText.setLineSpacing(UiUtil.dpf(activity, 2f), 1f);
        detailText.setPadding(0, UiUtil.dp(activity, 6), 0, 0);
        card.addView(detailText);
        body.addView(card);

        // Release notes (scrollable when visible)
        TextView notesView = new TextView(activity);
        notesView.setTextSize(12.5f);
        notesView.setTextColor(palette.inkSecondary);
        notesView.setLineSpacing(UiUtil.dpf(activity, 2f), 1f);
        notesView.setPadding(UiUtil.dp(activity, 14), UiUtil.dp(activity, 12),
                UiUtil.dp(activity, 14), UiUtil.dp(activity, 12));
        notesView.setBackground(UiUtil.rounded(activity, palette.surfaceVariant, 16f));
        notesView.setMaxHeight(UiUtil.dp(activity, 140));
        notesView.setVerticalScrollBarEnabled(true);
        notesView.setMovementMethod(new ScrollingMovementMethod());
        notesView.setVisibility(View.GONE);
        LinearLayout.LayoutParams notesLp = new LinearLayout.LayoutParams(-1, -2);
        notesLp.topMargin = UiUtil.dp(activity, 10);
        body.addView(notesView, notesLp);

        // Progress row (hidden unless downloading)
        LinearLayout progressBox = new LinearLayout(activity);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams pBoxLp = new LinearLayout.LayoutParams(-1, -2);
        pBoxLp.topMargin = UiUtil.dp(activity, 12);

        ProgressBar progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgressTintList(ColorStateList.valueOf(palette.primary));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(palette.surfaceVariant));
        progressBox.addView(progressBar, new LinearLayout.LayoutParams(-1, UiUtil.dp(activity, 8)));

        TextView progressLabel = new TextView(activity);
        progressLabel.setTextSize(12);
        progressLabel.setFontFeatureSettings("tnum");
        progressLabel.setTextColor(palette.inkSecondary);
        progressLabel.setPadding(0, UiUtil.dp(activity, 6), 0, 0);
        progressBox.addView(progressLabel);
        body.addView(progressBox, pBoxLp);

        // Primary CTA button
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

        // Secondary GitHub page button
        Button githubBtn = new Button(activity);
        githubBtn.setText(R.string.update_open_github);
        githubBtn.setAllCaps(false);
        githubBtn.setTextSize(14);
        githubBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        githubBtn.setStateListAnimator(null);
        githubBtn.setMinHeight(UiUtil.dp(activity, 44));
        githubBtn.setTextColor(palette.primary);
        githubBtn.setBackground(UiUtil.rippleRounded(activity, palette.surfaceAccentTint, palette.ripple, 22f));
        githubBtn.setVisibility(View.GONE);
        UiUtil.attachSpringPress(githubBtn);
        LinearLayout.LayoutParams ghLp = new LinearLayout.LayoutParams(-1, -2);
        ghLp.topMargin = UiUtil.dp(activity, 8);
        body.addView(githubBtn, ghLp);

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

        final AppUpdater.ReleaseInfo[] latestInfo = {null};
        final File[] readyApk = {null};
        final AtomicBoolean[] activeCancel = {null};
        final boolean[] dismissed = {false};

        Runnable setCheckingState = () -> {
            badgeText.setText(R.string.update_badge_checking);
            badgeText.setTextColor(palette.inkSecondary);
            badgeText.setBackground(UiUtil.rounded(activity, palette.surfaceVariant, 14f));
            statusTitle.setText(R.string.update_checking);
            statusTitle.setTextColor(palette.ink);
            detailText.setText(activity.getString(R.string.update_current_version, BuildConfig.VERSION_NAME));
            notesView.setVisibility(View.GONE);
            progressBox.setVisibility(View.GONE);
            githubBtn.setVisibility(View.GONE);
            primaryBtn.setText(R.string.update_check_again);
            primaryBtn.setEnabled(false);
            primaryBtn.setAlpha(0.55f);
        };

        Runnable triggerDownload = new Runnable() {
            @Override public void run() {
                AppUpdater.ReleaseInfo info = latestInfo[0];
                if (info == null || info.assetUrl() == null) return;
                badgeText.setText(R.string.update_badge_downloading);
                badgeText.setTextColor(palette.primary);
                badgeText.setBackground(UiUtil.rounded(activity, palette.surfaceAccentTint, 14f));
                statusTitle.setText(activity.getString(R.string.update_downloading, info.version()));
                progressBar.setIndeterminate(info.assetSize() <= 0);
                progressBar.setProgress(0);
                progressLabel.setText("0 B / " + (info.assetSize() > 0 ? UiUtil.formatBytes(info.assetSize()) : "—"));
                progressBox.setVisibility(View.VISIBLE);
                primaryBtn.setText(R.string.action_cancel);
                primaryBtn.setEnabled(true);
                primaryBtn.setAlpha(1.0f);
                primaryBtn.setOnClickListener(v -> {
                    UiUtil.hapticTick(v);
                    if (activeCancel[0] != null) activeCancel[0].set(true);
                });

                activeCancel[0] = AppUpdater.downloadAndVerify(activity, info, new AppUpdater.DownloadCallback() {
                    @Override public void onProgress(long bytesWritten, long totalBytes) {
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        if (totalBytes > 0) {
                            progressBar.setIndeterminate(false);
                            progressBar.setProgress((int) Math.min(1000L, (bytesWritten * 1000L) / totalBytes));
                            progressLabel.setText(UiUtil.formatBytes(bytesWritten) + " / " + UiUtil.formatBytes(totalBytes));
                        } else {
                            progressBar.setIndeterminate(true);
                            progressLabel.setText(UiUtil.formatBytes(bytesWritten));
                        }
                    }

                    @Override public void onVerifying() {
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        progressBar.setIndeterminate(true);
                        progressLabel.setText(R.string.update_verifying);
                        primaryBtn.setEnabled(false);
                        primaryBtn.setAlpha(0.55f);
                    }

                    @Override public void onReady(File apkFile) {
                        activeCancel[0] = null;
                        readyApk[0] = apkFile;
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        progressBox.setVisibility(View.GONE);
                        badgeText.setText(R.string.update_badge_ready);
                        badgeText.setTextColor(palette.primary);
                        badgeText.setBackground(UiUtil.rounded(activity, palette.surfaceAccentTint, 14f));
                        statusTitle.setText(R.string.update_ready_title);
                        detailText.setText(R.string.update_ready_desc);
                        primaryBtn.setText(R.string.update_install_now);
                        primaryBtn.setEnabled(true);
                        primaryBtn.setAlpha(1.0f);
                        primaryBtn.setOnClickListener(v -> {
                            UiUtil.hapticConfirm(v);
                            if (!AppUpdater.installApk(activity, apkFile)) {
                                Toast.makeText(activity, R.string.update_allow_unknown_sources, Toast.LENGTH_LONG).show();
                            }
                        });
                        if (!AppUpdater.installApk(activity, apkFile)) {
                            Toast.makeText(activity, R.string.update_allow_unknown_sources, Toast.LENGTH_LONG).show();
                        }
                    }

                    @Override public void onCancelled() {
                        activeCancel[0] = null;
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        progressBox.setVisibility(View.GONE);
                        badgeText.setText(R.string.update_badge_available);
                        statusTitle.setText(activity.getString(R.string.update_new_version_found, info.version()));
                        primaryBtn.setText(R.string.update_download_install);
                        primaryBtn.setEnabled(true);
                        primaryBtn.setAlpha(1.0f);
                        primaryBtn.setOnClickListener(v -> {
                            UiUtil.hapticConfirm(v);
                            run();
                        });
                    }

                    @Override public void onError(String message) {
                        activeCancel[0] = null;
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        progressBox.setVisibility(View.GONE);
                        badgeText.setText(R.string.update_badge_failed);
                        badgeText.setTextColor(palette.danger);
                        badgeText.setBackground(UiUtil.rounded(activity, palette.dangerTint, 14f));
                        statusTitle.setText(R.string.update_download_failed);
                        detailText.setText(message);
                        primaryBtn.setText(R.string.update_download_install);
                        primaryBtn.setEnabled(true);
                        primaryBtn.setAlpha(1.0f);
                        primaryBtn.setOnClickListener(v -> {
                            UiUtil.hapticConfirm(v);
                            run();
                        });
                    }
                });
            }
        };

        Runnable startCheck = new Runnable() {
            @Override public void run() {
                setCheckingState.run();
                AppUpdater.checkLatest(activity, new AppUpdater.CheckCallback() {
                    @Override public void onUpToDate(String currentVersion) {
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        badgeText.setText(R.string.update_badge_latest);
                        badgeText.setTextColor(palette.primary);
                        badgeText.setBackground(UiUtil.rounded(activity, palette.surfaceAccentTint, 14f));
                        statusTitle.setText(activity.getString(R.string.update_up_to_date, currentVersion));
                        detailText.setText(R.string.update_up_to_date_desc);
                        primaryBtn.setText(R.string.update_check_again);
                        primaryBtn.setEnabled(true);
                        primaryBtn.setAlpha(1.0f);
                        primaryBtn.setOnClickListener(v -> {
                            UiUtil.hapticTick(v);
                            run();
                        });
                    }

                    @Override public void onUpdateAvailable(AppUpdater.ReleaseInfo info) {
                        latestInfo[0] = info;
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        badgeText.setText(R.string.update_badge_available);
                        badgeText.setTextColor(palette.primary);
                        badgeText.setBackground(UiUtil.rounded(activity, palette.surfaceAccentTint, 14f));
                        statusTitle.setText(activity.getString(R.string.update_new_version_found, info.version()));
                        String sizeText = info.assetSize() > 0 ? UiUtil.formatBytes(info.assetSize()) : "";
                        detailText.setText(sizeText.isEmpty()
                                ? activity.getString(R.string.update_current_version, BuildConfig.VERSION_NAME)
                                : activity.getString(R.string.update_current_and_size, BuildConfig.VERSION_NAME, sizeText));

                        if (!info.notes().isEmpty()) {
                            notesView.setText(info.notes());
                            notesView.setVisibility(View.VISIBLE);
                        }
                        githubBtn.setVisibility(View.VISIBLE);
                        githubBtn.setOnClickListener(v -> {
                            UiUtil.hapticTick(v);
                            try {
                                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl())));
                            } catch (android.content.ActivityNotFoundException ignored) { }
                        });

                        if (info.assetUrl() != null) {
                            primaryBtn.setText(R.string.update_download_install);
                            primaryBtn.setEnabled(true);
                            primaryBtn.setAlpha(1.0f);
                            primaryBtn.setOnClickListener(v -> {
                                UiUtil.hapticConfirm(v);
                                triggerDownload.run();
                            });
                        } else {
                            primaryBtn.setText(R.string.update_open_github);
                            primaryBtn.setEnabled(true);
                            primaryBtn.setAlpha(1.0f);
                            primaryBtn.setOnClickListener(v -> {
                                UiUtil.hapticConfirm(v);
                                try {
                                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl())));
                                } catch (android.content.ActivityNotFoundException ignored) { }
                            });
                        }
                    }

                    @Override public void onError(String message) {
                        if (dismissed[0] || activity.isFinishing() || activity.isDestroyed()) return;
                        badgeText.setText(R.string.update_badge_failed);
                        badgeText.setTextColor(palette.danger);
                        badgeText.setBackground(UiUtil.rounded(activity, palette.dangerTint, 14f));
                        statusTitle.setText(R.string.update_check_failed);
                        detailText.setText(message);
                        primaryBtn.setText(R.string.update_check_again);
                        primaryBtn.setEnabled(true);
                        primaryBtn.setAlpha(1.0f);
                        primaryBtn.setOnClickListener(v -> {
                            UiUtil.hapticTick(v);
                            run();
                        });
                    }
                });
            }
        };

        closeBtn.setOnClickListener(v -> sheet.dismiss());
        sheet.setOnDismissListener(d -> {
            dismissed[0] = true;
            if (activeCancel[0] != null) activeCancel[0].set(true);
        });
        sheet.show();
        startCheck.run();
        return sheet;
    }
}

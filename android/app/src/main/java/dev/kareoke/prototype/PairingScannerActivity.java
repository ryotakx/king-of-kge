package dev.kareoke.prototype;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.TextureView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import dev.kareoke.prototype.ui.UiUtil;
import java.util.Collections;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressWarnings("deprecation")
public final class PairingScannerActivity extends AppCompatActivity implements TextureView.SurfaceTextureListener {
    static final String EXTRA_RESULT = "pairing-qr";
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean();
    private TextureView preview;
    private Camera camera;
    private boolean resumed;

    private final androidx.activity.result.ActivityResultLauncher<String> permission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), allowed -> {
                if (allowed) openCamera();
                else fail(R.string.device_pairing_cam_permission);
            });

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        var root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        preview = new TextureView(this);
        root.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        preview.setSurfaceTextureListener(this);

        var frame = new android.view.View(this);
        var border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setCornerRadius(UiUtil.dp(this, 18));
        border.setStroke(UiUtil.dp(this, 2), Color.WHITE);
        frame.setBackground(border);
        int edge = UiUtil.dp(this, 228);
        root.addView(frame, new FrameLayout.LayoutParams(edge, edge, Gravity.CENTER));

        var instruction = new TextView(this);
        instruction.setText(R.string.device_pairing_scan_hint);
        instruction.setTextSize(17);
        instruction.setTextColor(Color.WHITE);
        instruction.setGravity(Gravity.CENTER);
        instruction.setShadowLayer(3, 0, 1, Color.BLACK);
        var placement = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        placement.topMargin = edge + UiUtil.dp(this, 64);
        root.addView(instruction, placement);

        var close = new Button(this);
        close.setText(R.string.action_close);
        close.setOnClickListener(v -> finish());
        var button = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        button.topMargin = UiUtil.dp(this, 44);
        button.setMarginEnd(UiUtil.dp(this, 16));
        root.addView(close, button);
        setContentView(root);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED && state == null) {
            permission.launch(Manifest.permission.CAMERA);
        }
    }

    @Override protected void onResume() { super.onResume(); resumed = true; openCamera(); }
    @Override protected void onPause() { resumed = false; closeCamera(); super.onPause(); }
    @Override protected void onDestroy() { decoder.shutdownNow(); super.onDestroy(); }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) { openCamera(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) { }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) { closeCamera(); return true; }

    private void openCamera() {
        if (!resumed || isFinishing() || camera != null || !preview.isAvailable() ||
                checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            var info = new Camera.CameraInfo();
            int id = 0;
            for (; id < Camera.getNumberOfCameras(); id++) {
                Camera.getCameraInfo(id, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) break;
            }
            if (id == Camera.getNumberOfCameras()) { fail(R.string.device_pairing_no_camera); return; }
            camera = Camera.open(id);
            Camera.Parameters parameters = camera.getParameters();
            Camera.Size size = parameters.getSupportedPreviewSizes().stream()
                    .min(Comparator.comparingInt(value -> Math.abs(value.width - 1280) + Math.abs(value.height - 720)))
                    .orElse(parameters.getPreviewSize());
            parameters.setPreviewSize(size.width, size.height);
            parameters.setPreviewFormat(ImageFormat.NV21);
            if (parameters.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(parameters);
            camera.setDisplayOrientation(info.orientation);
            adjustPreview(size, info.orientation);
            camera.setPreviewTexture(preview.getSurfaceTexture());
            camera.setPreviewCallbackWithBuffer((bytes, source) -> readFrame(bytes, source, size));
            int bytes = size.width * size.height * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8;
            camera.addCallbackBuffer(new byte[bytes]);
            camera.startPreview();
        } catch (Exception unavailable) {
            closeCamera();
            fail(R.string.device_pairing_cam_unavailable);
        }
    }

    private void adjustPreview(Camera.Size size, int orientation) {
        boolean rotated = orientation % 180 != 0;
        float width = rotated ? size.height : size.width;
        float height = rotated ? size.width : size.height;
        float viewportWidth = preview.getWidth();
        float viewportHeight = preview.getHeight();
        if (viewportWidth <= 0 || viewportHeight <= 0) return;
        float ratio = Math.max(viewportWidth / width, viewportHeight / height);
        var transform = new Matrix();
        transform.setScale(width * ratio / viewportWidth, height * ratio / viewportHeight,
                viewportWidth / 2, viewportHeight / 2);
        preview.setTransform(transform);
    }

    private void readFrame(byte[] bytes, Camera source, Camera.Size size) {
        if (bytes == null || source != camera || !resumed) return;
        if (!decoding.compareAndSet(false, true)) { source.addCallbackBuffer(bytes); return; }
        decoder.execute(() -> {
            String code = findCode(bytes, size.width, size.height);
            runOnUiThread(() -> {
                decoding.set(false);
                if (camera != source || !resumed || isFinishing()) return;
                if (code == null) source.addCallbackBuffer(bytes);
                else {
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, code));
                    finish();
                }
            });
        });
    }

    static String findCode(byte[] bytes, int width, int height) {
        try {
            var luminance = new PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false);
            var hints = Collections.singletonMap(DecodeHintType.TRY_HARDER, true);
            var result = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(luminance)), hints);
            if (result.getBarcodeFormat() != BarcodeFormat.QR_CODE) return null;
            String code = result.getText();
            DevicePairing.Address.read(code);
            return code;
        } catch (ReaderException | org.json.JSONException | IllegalArgumentException unavailable) {
            return null;
        }
    }

    private void closeCamera() {
        Camera opened = camera;
        camera = null;
        if (opened == null) return;
        opened.setPreviewCallbackWithBuffer(null);
        opened.release();
    }

    private void fail(int messageRes) {
        Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show();
        finish();
    }
}

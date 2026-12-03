package dev.kareoke.prototype;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Base64;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class DevicePairingTest {
    private static final int BASE64 = Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP;

    @Test public void scannerAcceptsMacPairingQRAndIgnoresOtherQRCodes() throws Exception {
        String code = "K2." + Base64.encodeToString(new JSONObject()
                .put("h", new JSONArray().put("192.168.1.10")).put("p", 33000)
                .put("f", Base64.encodeToString(new byte[32], BASE64))
                .put("t", Base64.encodeToString(new byte[24], BASE64))
                .toString().getBytes(StandardCharsets.UTF_8), BASE64);
        assertEquals(code, decodeQR(code));
        assertEquals(33000, DevicePairing.Address.read(code).port());
        assertNull(decodeQR("https://example.com"));
        assertThrows(org.json.JSONException.class, () -> DevicePairing.Address.read("K1.old"));
    }

    @Test public void macPairingStaysConnectedWithBothTransferWindowsClosed() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("true".equals(args.getString("deviceLinkLan")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        Bitmap bitmap = BitmapFactory.decodeFile(new File(context.getFilesDir(), "device-link-qa.png").getPath());
        assertNotNull(bitmap);
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        byte[] luma = new byte[width * height];
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int i = 0; i < pixels.length; i++) luma[i] = (byte) (pixels[i] & 255);
        bitmap.recycle();
        String code = PairingScannerActivity.findCode(luma, width, height);
        assertNotNull("The phone scanner failed to decode the real Mac QR", code);
        AtomicReference<DevicePairing.State> state = new AtomicReference<>();
        Consumer<DevicePairing.State> observer = state::set;
        instrumentation.runOnMainSync(() -> DevicePairing.observe(observer));
        var library = new LibraryRepository(context);
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> DevicePairing.start(activity, code));
            await(() -> state.get().phase() == DevicePairing.Phase.CONNECTED, 25_000);
            assertTrue(instrumentation.getUiAutomation().performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME));
            await(() -> state.get().message().contains("4 items received") ||
                    state.get().message().contains("已接收 4 项"), 25_000);
            assertEquals(DevicePairing.Phase.CONNECTED, state.get().phase());
            String expected = args.getString("deviceLinkTitle", "Device Link QA");
            assertTrue(library.listTracksBlocking().stream().anyMatch(track -> expected.equals(track.title)));
            SystemClock.sleep(47_000);
            assertEquals(DevicePairing.Phase.CONNECTED, state.get().phase());
            instrumentation.runOnMainSync(DevicePairing::send);
            await(() -> state.get().message().contains("items sent") ||
                    state.get().message().contains("已发送 "), 35_000);
            assertEquals(DevicePairing.Phase.CONNECTED, state.get().phase());
            instrumentation.runOnMainSync(DevicePairing::disconnect);
            await(() -> state.get().phase() == DevicePairing.Phase.IDLE, 5_000);
        } finally {
            library.close();
            instrumentation.runOnMainSync(() -> DevicePairing.removeObserver(observer));
        }
    }

    private static String decodeQR(String value) throws Exception {
        var matrix = new QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 320, 320);
        byte[] bytes = new byte[320 * 320];
        for (int y = 0; y < 320; y++) {
            for (int x = 0; x < 320; x++) bytes[y * 320 + x] = matrix.get(x, y) ? 0 : (byte) 255;
        }
        return PairingScannerActivity.findCode(bytes, 320, 320);
    }

    private static void await(BooleanSupplier condition, long timeout) {
        long end = SystemClock.elapsedRealtime() + timeout;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100);
        assertTrue("Timed out waiting for the Mac link", condition.getAsBoolean());
    }
}

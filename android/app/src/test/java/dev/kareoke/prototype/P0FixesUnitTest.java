package dev.kareoke.prototype;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import dev.kareoke.prototype.ui.ThemePalette;
import dev.kareoke.prototype.ui.practice.LyricsAdapter;
import dev.kareoke.prototype.ui.practice.VocalMixHelper;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public final class P0FixesUnitTest {
    @Test
    public void vocalMixCyclesFourModesIncludingVocalSolo() {
        assertEquals(3, VocalMixHelper.modeIndex(0, true));
        assertEquals(3, VocalMixHelper.modeIndex(100, true));
        int[] s1 = VocalMixHelper.nextCycleState(100, false, 30);
        assertEquals(30, s1[0]);
        assertEquals(0, s1[1]);
        int[] s2 = VocalMixHelper.nextCycleState(30, false, 30);
        assertEquals(0, s2[0]);
        assertEquals(0, s2[1]);
        int[] s3 = VocalMixHelper.nextCycleState(0, false, 30);
        assertEquals(1, s3[1]);
        int[] s4 = VocalMixHelper.nextCycleState(0, true, 30);
        assertEquals(100, s4[0]);
        assertEquals(0, s4[1]);
    }

    @Test
    public void decodeLyricsBytesSupportsUtf16ShiftJisAndGb18030() {
        String sample = "[00:01.00]中文歌词测试\n";
        byte[] bomLe = new byte[]{(byte) 0xff, (byte) 0xfe};
        byte[] utf16 = sample.getBytes(StandardCharsets.UTF_16LE);
        byte[] full = new byte[bomLe.length + utf16.length];
        System.arraycopy(bomLe, 0, full, 0, bomLe.length);
        System.arraycopy(utf16, 0, full, bomLe.length, utf16.length);
        assertEquals(sample, LibraryRepository.decodeLyricsBytes(full));

        String jp = "[00:01.00]あいうえお かきくけこ\n[00:02.00]さしすせそ たちつてと\n";
        byte[] sjis = jp.getBytes(Charset.forName("Shift_JIS"));
        assertTrue(LibraryRepository.decodeLyricsBytes(sjis).contains("あいうえお"));

        String zh = "[00:01.00]夜空中最亮的星 能否听清\n";
        byte[] gb = zh.getBytes(Charset.forName("GB18030"));
        assertTrue(LibraryRepository.decodeLyricsBytes(gb).contains("夜空中最亮的星"));
    }
    @Test
    public void phoneTransferHeadersRejectCrossSiteAndUntrustedHosts() {
        Map<String, String> okLan = new HashMap<>();
        okLan.put("host", "192.168.1.25:53987");
        okLan.put("origin", "http://192.168.1.25:53987");
        assertTrue(PhoneTransferServer.isAllowedRequestHeaders(okLan, "192.168.1.25:53987"));

        Map<String, String> okLoopback = new HashMap<>();
        okLoopback.put("host", "127.0.0.1:53987");
        assertTrue(PhoneTransferServer.isAllowedRequestHeaders(okLoopback, null));

        Map<String, String> okLocalhost = new HashMap<>();
        okLocalhost.put("host", "localhost:53987");
        okLocalhost.put("origin", "http://localhost:53987");
        assertTrue(PhoneTransferServer.isAllowedRequestHeaders(okLocalhost, null));

        Map<String, String> badHost = new HashMap<>();
        badHost.put("host", "evil.com:53987");
        assertFalse(PhoneTransferServer.isAllowedRequestHeaders(badHost, "192.168.1.25:53987"));

        Map<String, String> badOrigin = new HashMap<>();
        badOrigin.put("host", "192.168.1.25:53987");
        badOrigin.put("origin", "https://evil.com");
        assertFalse(PhoneTransferServer.isAllowedRequestHeaders(badOrigin, "192.168.1.25:53987"));

        Map<String, String> nullOrigin = new HashMap<>();
        nullOrigin.put("host", "127.0.0.1:53987");
        nullOrigin.put("origin", "null");
        assertFalse(PhoneTransferServer.isAllowedRequestHeaders(nullOrigin, null));

        Map<String, String> crossSite = new HashMap<>();
        crossSite.put("host", "127.0.0.1:53987");
        crossSite.put("sec-fetch-site", "cross-site");
        assertFalse(PhoneTransferServer.isAllowedRequestHeaders(crossSite, null));
    }

    @Test
    public void phoneTransferExtractsBoundaryRobustly() {
        assertEquals("abc123", PhoneTransferServer.extractMultipartBoundary(
                "Multipart/Form-Data; Boundary=\"abc123\"; charset=utf-8"));
        assertEquals("----Boundary", PhoneTransferServer.extractMultipartBoundary(
                "multipart/form-data; boundary=----Boundary"));
        assertNull(PhoneTransferServer.extractMultipartBoundary("application/json"));
        assertNull(PhoneTransferServer.extractMultipartBoundary("multipart/form-data; boundary="));
        assertNull(PhoneTransferServer.extractMultipartBoundary("multipart/form-data; boundary=a\rb"));
    }

    @Test
    public void devicePairingAllowsOnlyPrivateLanIpv4() {
        assertTrue(DevicePairing.Address.isPrivateLanIpv4("10.0.0.5"));
        assertTrue(DevicePairing.Address.isPrivateLanIpv4("172.16.0.1"));
        assertTrue(DevicePairing.Address.isPrivateLanIpv4("172.31.255.254"));
        assertTrue(DevicePairing.Address.isPrivateLanIpv4("192.168.1.10"));

        assertFalse(DevicePairing.Address.isPrivateLanIpv4("8.8.8.8"));
        assertFalse(DevicePairing.Address.isPrivateLanIpv4("172.15.0.1"));
        assertFalse(DevicePairing.Address.isPrivateLanIpv4("172.32.0.1"));
        assertFalse(DevicePairing.Address.isPrivateLanIpv4("169.254.1.1"));
        assertFalse(DevicePairing.Address.isPrivateLanIpv4("127.0.0.1"));
        assertFalse(DevicePairing.Address.isPrivateLanIpv4("224.0.0.1"));
        assertFalse(DevicePairing.Address.isPrivateLanIpv4("255.255.255.255"));
    }

    @Test
    public void ncmDecoderHasMagicDetectsOnlyCtenfdam() throws Exception {
        File dir = Files.createTempDirectory("ncm-magic-").toFile();
        try {
            File ncm = new File(dir, "sample.ncm");
            try (FileOutputStream out = new FileOutputStream(ncm)) {
                out.write("CTENFDAM\0\0".getBytes(StandardCharsets.US_ASCII));
            }
            File flac = new File(dir, "sample.flac");
            try (FileOutputStream out = new FileOutputStream(flac)) {
                out.write("fLaC\0\0\0\0".getBytes(StandardCharsets.US_ASCII));
            }
            File shortFile = new File(dir, "short.bin");
            try (FileOutputStream out = new FileOutputStream(shortFile)) {
                out.write("CTEN".getBytes(StandardCharsets.US_ASCII));
            }
            assertTrue(NcmDecoder.hasMagic(ncm));
            assertFalse(NcmDecoder.hasMagic(flac));
            assertFalse(NcmDecoder.hasMagic(shortFile));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    @Test
    public void sampleWriterConverts24And32BitPcmAndRejectsInvalidFormats() throws Exception {
        File dir = Files.createTempDirectory("sample-writer-").toFile();
        try {
            File wav24 = new File(dir, "out24.wav");
            try (AudioDecoder.SampleWriter writer = new AudioDecoder.SampleWriter(wav24)) {
                // Simulate initial inputFormat configure followed by HE-AAC format update before writes
                writer.configure(24000, 1);
                writer.configure(48000, 1);
                ByteBuffer pcm24 = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
                // Sample 1: 0x123456 -> high 16 bits = 0x1234
                pcm24.put((byte) 0x56).put((byte) 0x34).put((byte) 0x12);
                // Sample 2: -1 in 24-bit (0x800000) -> high 16 bits = 0x8000
                pcm24.put((byte) 0x00).put((byte) 0x00).put((byte) 0x80);
                pcm24.flip();
                writer.write(pcm24, AudioDecoder.MediaCodecInfoCompat.PCM_24BIT_PACKED);
                writer.finish();
                writer.close(); // idempotent close
            }
            byte[] bytes24 = Files.readAllBytes(wav24.toPath());
            assertEquals(48, bytes24.length);
            ByteBuffer header24 = ByteBuffer.wrap(bytes24).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(48000, header24.getInt(24));
            assertEquals(16, header24.getShort(34));
            assertEquals(4, header24.getInt(40));
            assertArrayEquals(new byte[]{0x34, 0x12, 0x00, (byte) 0x80},
                    new byte[]{bytes24[44], bytes24[45], bytes24[46], bytes24[47]});

            File wav32 = new File(dir, "out32.wav");
            try (AudioDecoder.SampleWriter writer = new AudioDecoder.SampleWriter(wav32)) {
                writer.configure(44100, 1);
                ByteBuffer pcm32 = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder());
                pcm32.putInt(0x7fff0000);
                pcm32.putInt(0x80000000);
                pcm32.flip();
                writer.write(pcm32, AudioDecoder.MediaCodecInfoCompat.PCM_32BIT);
                writer.finish();
            }
            byte[] bytes32 = Files.readAllBytes(wav32.toPath());
            assertEquals(48, bytes32.length);
            assertArrayEquals(new byte[]{(byte) 0xff, 0x7f, 0x00, (byte) 0x80},
                    new byte[]{bytes32[44], bytes32[45], bytes32[46], bytes32[47]});

            File multiChannel = new File(dir, "mc.wav");
            try (AudioDecoder.SampleWriter writer = new AudioDecoder.SampleWriter(multiChannel)) {
                assertThrows(IOException.class, () -> writer.configure(48000, 6));
                writer.configure(44100, 2);
                ByteBuffer buf = ByteBuffer.allocate(4);
                assertThrows(IOException.class, () -> writer.write(buf, 999));
            }
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    @Test
    public void lyricsAdapterNeedsBackgroundRebindHandlesInitialUnsetStateAndThemeChanges() {
        ThemePalette forestLight = ThemePalette.resolve(AppTheme.FOREST, false);
        ThemePalette forestDark = ThemePalette.resolve(AppTheme.FOREST, true);
        ThemePalette oceanLight = ThemePalette.resolve(AppTheme.OCEAN, false);

        // Fresh ViewHolder (-1, null) must trigger rebind without unboxing null
        assertTrue(LyricsAdapter.needsBackgroundRebind(-1, false, null, forestLight));
        assertTrue(LyricsAdapter.needsBackgroundRebind(-1, true, null, forestLight));

        // Same selection state and palette must skip rebind
        assertFalse(LyricsAdapter.needsBackgroundRebind(0, false, forestLight, forestLight));
        assertFalse(LyricsAdapter.needsBackgroundRebind(1, true, forestDark, forestDark));

        // Selection change or theme/night-mode change must trigger rebind
        assertTrue(LyricsAdapter.needsBackgroundRebind(0, true, forestLight, forestLight));
        assertTrue(LyricsAdapter.needsBackgroundRebind(1, false, forestLight, forestLight));
        assertTrue(LyricsAdapter.needsBackgroundRebind(0, false, forestLight, forestDark));
        assertTrue(LyricsAdapter.needsBackgroundRebind(0, false, forestLight, oceanLight));
    }
}

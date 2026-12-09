package dev.kareoke.prototype;

// NCM parsing based on magic-akari/ncmc ncm_core (MIT), commit 4faead9.
// Only the encrypted audio payload is restored; metadata and artwork are skipped.
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

final class NcmDecoder {
    private static final byte[] CORE = "hzHRAmso5kInbaxW".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_FIELD = 16 * 1024 * 1024;
    private static int length(DataInputStream in) throws IOException {
        long n = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
        if (n > MAX_FIELD) throw new IOException(LocaleUtil.appStr(R.string.err_ncm_header_too_large, "NCM header too large"));
        return (int) n;
    }
    private static void skip(DataInputStream in, int n) throws IOException {
        byte[] b = new byte[8192];
        while (n > 0) { int count = in.read(b, 0, Math.min(n, b.length)); if (count < 0) throw new EOFException(); n -= count; }
    }
    static boolean hasMagic(File file) throws IOException {
        if (file == null || !file.isFile() || file.length() < 8) return false;
        byte[] header = new byte[8];
        try (InputStream in = new FileInputStream(file)) {
            int read = 0;
            while (read < 8) {
                int n = in.read(header, read, 8 - read);
                if (n < 0) return false;
                read += n;
            }
        }
        return Arrays.equals(header, "CTENFDAM".getBytes(StandardCharsets.US_ASCII));
    }

    static void decode(File input, File output) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(input)));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(output))) {
            byte[] header = new byte[10]; in.readFully(header);
            if (!Arrays.equals(Arrays.copyOf(header, 8), "CTENFDAM".getBytes(StandardCharsets.US_ASCII)))
                throw new IOException(LocaleUtil.appStr(R.string.err_ncm_unsupported, "Unsupported NCM file"));
            int n = length(in);
            if (n < 16 || n % 16 != 0)
                throw new IOException(LocaleUtil.appStr(R.string.err_ncm_invalid_key_length, "Invalid NCM key length"));
            byte[] encrypted = new byte[n]; in.readFully(encrypted);
            for (int i = 0; i < n; i++) encrypted[i] ^= 0x64;
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(CORE, "AES"));
            byte[] key = cipher.doFinal(encrypted);
            byte[] prefix = "neteasecloudmusic".getBytes(StandardCharsets.US_ASCII);
            if (key.length <= prefix.length || !Arrays.equals(prefix, Arrays.copyOf(key, prefix.length)))
                throw new IOException(LocaleUtil.appStr(R.string.err_ncm_invalid_key, "Invalid NCM key"));
            key = Arrays.copyOfRange(key, prefix.length, key.length);
            int[] state = new int[256]; for (int i = 0; i < 256; i++) state[i] = i;
            int j = 0;
            for (int i = 0; i < 256; i++) { j = (j + state[i] + (key[i % key.length] & 255)) & 255; int t=state[i]; state[i]=state[j]; state[j]=t; }
            byte[] mask = new byte[256];
            for (int i = 0; i < 256; i++) { int a=(i+1)&255, b=(a+state[a])&255; mask[i]=(byte)state[(state[a]+state[b])&255]; }
            skip(in, length(in)); skip(in, 5);
            int offset = length(in), image = length(in);
            if (image > offset) throw new IOException(LocaleUtil.appStr(R.string.err_ncm_invalid_artwork, "Invalid NCM artwork length"));
            skip(in, offset);
            byte[] buf = new byte[65536]; long total=0; int count;
            while ((count=in.read(buf)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(LocaleUtil.appStr(R.string.err_ncm_canceled, "Import canceled"));
                for (int i=0; i<count; i++) buf[i] ^= mask[(int)((total+i)&255)];
                out.write(buf, 0, count); total += count;
                if (total > 100L*1024*1024) throw new IOException(LocaleUtil.appStr(R.string.err_audio_exceeds_100mb, "Audio exceeds 100 MiB"));
            }
            if (total < 12) throw new IOException(LocaleUtil.appStr(R.string.err_ncm_incomplete, "Incomplete NCM audio"));
        } catch (Exception | Error e) { output.delete(); throw e; }
    }
}

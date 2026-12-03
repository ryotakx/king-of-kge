package dev.kareoke.prototype;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Model provenance embedded in the FLAC itself, so replacement cannot detach it. */
final class AccompanimentModel {
    static final String KIM = "mel-band-roformer-kim";

    static String read(File file) {
        if (!file.isFile()) return "missing";
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            if (in.readInt() != 0x664c6143) return "unknown";
            boolean last = false;
            while (!last && in.getFilePointer() + 4 <= in.length()) {
                int header = in.readUnsignedByte();
                last = (header & 128) != 0;
                int length = (in.readUnsignedByte() << 16) | (in.readUnsignedByte() << 8) | in.readUnsignedByte();
                long end = in.getFilePointer() + length;
                if (end > in.length()) return "unknown";
                if ((header & 127) == 4 && length <= 1024 * 1024) {
                    byte[] data = new byte[length];
                    in.readFully(data);
                    java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    if (b.remaining() < 4) return "unknown";
                    int vendor = b.getInt();
                    if (vendor < 0 || vendor > b.remaining() - 4) return "unknown";
                    b.position(b.position() + vendor);
                    int count = b.getInt();
                    for (int i = 0; i < count && b.remaining() >= 4; i++) {
                        int size = b.getInt();
                        if (size < 0 || size > b.remaining()) return "unknown";
                        byte[] value = new byte[size]; b.get(value);
                        String comment = new String(value, StandardCharsets.UTF_8);
                        if (comment.equalsIgnoreCase("KAREOKE_MODEL=" + KIM)) return KIM;
                    }
                }
                in.seek(end);
            }
        } catch (Exception ignored) { }
        return "unknown";
    }
    private AccompanimentModel() { }
}

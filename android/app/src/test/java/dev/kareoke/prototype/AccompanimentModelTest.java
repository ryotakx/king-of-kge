package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class AccompanimentModelTest {
    @Test public void recognizesAccompanimentFilenamesWithoutRejectingOriginals() {
        assertEquals(true, LibraryRepository.isAccompanimentName("歌曲.instrumental.flac"));
        assertEquals(true, LibraryRepository.isAccompanimentName("歌曲.INSTRUMENTAL"));
        assertEquals(false, LibraryRepository.isAccompanimentName("歌曲.flac"));
        assertEquals(false, LibraryRepository.isAccompanimentName("instrumental melody.flac"));
    }
    @Test public void readsKimAndDoesNotGuessOldFiles() throws Exception {
        File file = File.createTempFile("model", ".flac");
        try {
            byte[] comment = "KAREOKE_MODEL=mel-band-roformer-kim".getBytes(StandardCharsets.UTF_8);
            ByteBuffer block = ByteBuffer.allocate(12 + comment.length).order(ByteOrder.LITTLE_ENDIAN);
            block.putInt(0).putInt(1).putInt(comment.length).put(comment);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(new byte[]{'f','L','a','C', (byte) 0x84, 0, 0, (byte) block.capacity()});
                out.write(block.array());
            }
            assertEquals(AccompanimentModel.KIM, AccompanimentModel.read(file));
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(new byte[]{'f','L','a','C',(byte)0x80,0,0,0}); }
            assertEquals("unknown", AccompanimentModel.read(file));
        } finally { file.delete(); }
    }
}

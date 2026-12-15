package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public final class V17ModelAndPlaybackTest {
    @Test
    public void playbackEndModeCyclesAndParses() {
        assertEquals(PlaybackEndMode.STOP, PlaybackEndMode.fromKey(null));
        assertEquals(PlaybackEndMode.STOP, PlaybackEndMode.fromKey("unknown"));
        assertEquals(PlaybackEndMode.REPEAT_ONE, PlaybackEndMode.fromKey("repeat_one"));
        assertEquals(PlaybackEndMode.SEQUENCE, PlaybackEndMode.fromKey("sequence"));

        assertEquals(PlaybackEndMode.REPEAT_ONE, PlaybackEndMode.STOP.next());
        assertEquals(PlaybackEndMode.SEQUENCE, PlaybackEndMode.REPEAT_ONE.next());
        assertEquals(PlaybackEndMode.STOP, PlaybackEndMode.SEQUENCE.next());
    }

    @Test
    public void modelIdNormalizationHandlesLegacyAndCanonicalNames() {
        assertEquals("ht-demucs", AccompanimentModelStore.canonicalModelId(null));
        assertEquals("ht-demucs", AccompanimentModelStore.canonicalModelId("htdemucs"));
        assertEquals("ht-demucs", AccompanimentModelStore.canonicalModelId("htdemucs-v2"));
        assertEquals("ht-demucs", AccompanimentModelStore.canonicalModelId("HT-DEMUCS"));
        assertEquals("mel-band-roformer-kim", AccompanimentModelStore.canonicalModelId("kim"));
        assertEquals("mel-band-roformer-kim",
                AccompanimentModelStore.canonicalModelId("mel-band-roformer-kim"));
    }

    @Test
    public void persistentModelPathLivesUnderFilesDirNotCache() throws IOException {
        File root = Files.createTempDirectory("kareoke-model-path").toFile();
        try {
            File target = AccompanimentModelStore.modelFile(root);
            assertEquals(new File(new File(root, "models"), "ht-demucs-unified-v1.onnx"), target);
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    public void installVerifiedPartPromotesValidAndProtectsExistingOnMismatch() throws IOException {
        File root = Files.createTempDirectory("kareoke-part-install").toFile();
        try {
            File dest = new File(new File(root, "models"), "ht-demucs-unified-v1.onnx");
            File partValid = new File(root, "valid.part");
            byte[] validBytes = "verified-onnx-payload-v1".getBytes(StandardCharsets.UTF_8);
            Files.write(partValid.toPath(), validBytes);
            String sha = AccompanimentModelStore.sha256Hex(partValid);

            assertTrue(AccompanimentModelStore.installVerifiedPart(partValid, dest, sha));
            assertTrue(dest.isFile());
            assertFalse(partValid.exists());
            assertEquals("verified-onnx-payload-v1",
                    new String(Files.readAllBytes(dest.toPath()), StandardCharsets.UTF_8));

            File partBad = new File(root, "bad.part");
            Files.write(partBad.toPath(), "corrupt-payload".getBytes(StandardCharsets.UTF_8));
            assertFalse(AccompanimentModelStore.installVerifiedPart(partBad, dest, sha));
            assertFalse(partBad.exists());
            assertEquals("verified-onnx-payload-v1",
                    new String(Files.readAllBytes(dest.toPath()), StandardCharsets.UTF_8));
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    public void migrateLegacyCodeCacheModelOnlyWhenChecksumMatches() throws IOException {
        File root = Files.createTempDirectory("kareoke-migrate").toFile();
        try {
            File filesDir = new File(root, "files");
            File cacheDir = new File(root, "code_cache");
            Files.createDirectories(filesDir.toPath());
            Files.createDirectories(cacheDir.toPath());

            File legacy = new File(cacheDir, "htdemucs-v2.onnx");
            Files.write(legacy.toPath(), "legacy-htdemucs-weights".getBytes(StandardCharsets.UTF_8));
            String expectedSha = AccompanimentModelStore.sha256Hex(legacy);

            StringBuilder wrongBuilder = new StringBuilder();
            for (int i = 0; i < 64; i++) wrongBuilder.append('0');
            String wrongSha = wrongBuilder.toString();
            assertFalse(AccompanimentModelStore.migrateLegacyIfPresent(filesDir, cacheDir, wrongSha));
            assertFalse(AccompanimentModelStore.modelFile(filesDir).exists());
            assertTrue(legacy.exists());

            assertTrue(AccompanimentModelStore.migrateLegacyIfPresent(filesDir, cacheDir, expectedSha));
            File migrated = AccompanimentModelStore.modelFile(filesDir);
            assertTrue(migrated.isFile());
            assertEquals("legacy-htdemucs-weights",
                    new String(Files.readAllBytes(migrated.toPath()), StandardCharsets.UTF_8));
            assertFalse(legacy.exists());
        } finally {
            deleteRecursively(root);
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }
}

package dev.kareoke.prototype;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class AccompanimentTest {
    private static final int RATE = 44_100;
    private static final int FRAMES = 4 * RATE;
    private File temporary;
    private File original;
    private File accompaniment;

    @Before public void prepareFiles() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        temporary = Files.createTempDirectory(context.getCacheDir().toPath(), "accompaniment-").toFile();
        original = new File(temporary, "original.wav");
        accompaniment = new File(temporary, "accompaniment.flac");
        ByteBuffer wav = ByteBuffer.allocate(44 + FRAMES * 4).order(ByteOrder.LITTLE_ENDIAN);
        wav.putInt(0x46464952).putInt(wav.capacity() - 8).putInt(0x45564157);
        wav.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 2);
        wav.putInt(RATE).putInt(RATE * 4).putShort((short) 4).putShort((short) 16);
        wav.putInt(0x61746164).putInt(FRAMES * 4);
        for (int frame = 0; frame < FRAMES; frame++) {
            short sample = (short) (8192 * Math.sin(2 * Math.PI * 440 * frame / RATE));
            wav.putShort(sample).putShort(sample);
        }
        Files.write(original.toPath(), wav.array());
        try (InputStream fixture = instrumentation.getContext().getAssets().open("accompaniment-660hz.flac")) {
            Files.copy(fixture, accompaniment.toPath());
        }
    }

    @After public void deleteFiles() {
        File[] files = temporary == null ? null : temporary.listFiles();
        if (files != null) for (File file : files) file.delete();
        if (temporary != null) temporary.delete();
    }

    @Test public void switchesNativeAudioWithoutRestartingTheSourceCursor() {
        long engine = NativeEngine.open(original.getAbsolutePath());
        try {
            NativeEngine.attachAccompaniment(engine, accompaniment.getAbsolutePath());
            NativeEngine.configure(engine, 0, FRAMES, 0, 1);
            float[] output = new float[2 * (FRAMES + RATE)];
            int cursor = renderTo(engine, output, 0, RATE);
            NativeEngine.selectAccompaniment(engine, true);
            cursor = renderTo(engine, output, cursor, 2 * RATE);
            NativeEngine.selectAccompaniment(engine, false);
            int finished = renderTo(engine, output, cursor, output.length / 2);
            assertTrue(finished >= FRAMES);
            long[] stats = new long[5];
            NativeEngine.stats(engine, stats);
            assertEquals(originalInputFrames(), stats[0]);
            assertTone(output, RATE / 2, 440, 660);
            assertTone(output, 3 * RATE / 2, 660, 440);
            assertTone(output, 5 * RATE / 2, 440, 660);
        } finally {
            NativeEngine.close(engine);
        }
    }

    @Test public void mixesIntermediateRatioWithoutRestartingTheSourceCursor() {
        long engine = NativeEngine.open(original.getAbsolutePath());
        try {
            NativeEngine.attachAccompaniment(engine, accompaniment.getAbsolutePath());
            NativeEngine.configure(engine, 0, FRAMES, 0, 1);
            float[] output = new float[2 * (FRAMES + RATE)];
            int cursor = renderTo(engine, output, 0, RATE);
            NativeEngine.setAccompanimentMix(engine, 1.0f);
            cursor = renderTo(engine, output, cursor, 2 * RATE);
            NativeEngine.setAccompanimentMix(engine, 0.70f);
            cursor = renderTo(engine, output, cursor, 3 * RATE);
            NativeEngine.setAccompanimentMix(engine, 0.0f);
            int finished = renderTo(engine, output, cursor, output.length / 2);
            assertTrue(finished >= FRAMES);
            long[] stats = new long[5];
            NativeEngine.stats(engine, stats);
            assertEquals(originalInputFrames(), stats[0]);

            double base440 = tone(output, RATE / 2, 440);
            double base660 = tone(output, 3 * RATE / 2, 660);
            double mix440 = tone(output, 5 * RATE / 2, 440);
            double mix660 = tone(output, 5 * RATE / 2, 660);
            assertTrue("unexpected baseline 440=" + base440, base440 > 0.025);
            assertTrue("unexpected baseline 660=" + base660, base660 > 0.025);
            assertEquals(0.30, mix440 / base440, 0.04);
            assertEquals(0.70, mix660 / base660, 0.05);
            assertTone(output, 7 * RATE / 2, 440, 660);
        } finally {
            NativeEngine.close(engine);
        }
    }

    @Test public void publishesMatchingFlacAndDeletesItWithTheTrack() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (var repository = new TestRepository(context)) {
            var imported = new Result<LibraryRepository.CurrentTrack>();
            repository.library.importAudio(Uri.fromFile(original), "Accompaniment test.wav", imported);
            TrackEntity track = imported.get().track;
            try {
                AudioDecoder.Result source = repository.library.prepareForGeneration(track);
                assertThrows(IllegalStateException.class,
                        () -> repository.library.publishGenerated(track, source, original));
                assertThrows(IllegalStateException.class, () -> NativeEngine.validateAccompaniment(
                        accompaniment.getAbsolutePath(), 48_000, 2, FRAMES));
                File broken = new File(temporary, "truncated.flac");
                byte[] complete = Files.readAllBytes(accompaniment.toPath());
                Files.write(broken.toPath(), Arrays.copyOf(complete, complete.length / 2));
                assertThrows(IllegalStateException.class,
                        () -> repository.library.publishGenerated(track, source, broken));

                File asset = LibraryRepository.accompanimentFile(context, track.id);
                File staged = repository.library.generationFile(track).getParentFile();
                File fixture = File.createTempFile("test-", ".part", staged);
                try {
                    Files.copy(accompaniment.toPath(), fixture.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    assertTrue(repository.library.publishGenerated(track, source, fixture));
                } finally {
                    fixture.delete();
                }
                assertTrue(asset.isFile());
                var playback = new Result<LibraryRepository.PlayableTrack>();
                repository.library.preparePlayback(track, playback);
                assertEquals(asset, playback.get().accompaniment);

                var deleted = new Result<LibraryRepository.CurrentTrack>();
                repository.library.deleteTrack(track.id, deleted);
                deleted.get();
                assertFalse(asset.exists());
            } finally {
                if (repository.library.getTrackBlocking(track.id) != null) {
                    var cleanup = new Result<LibraryRepository.CurrentTrack>();
                    repository.library.deleteTrack(track.id, cleanup);
                    cleanup.get();
                }
            }
        }
    }

    @Test public void playingAndGapSwitchesPreserveLoopAndPlaybackParameters() throws Exception {
        LinkedBlockingQueue<PlaybackController.StateSnapshot> states = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<String> errors = new LinkedBlockingQueue<>();
        try (var playback = new PlaybackController(new PlaybackController.Listener() {
            @Override public void onState(PlaybackController.StateSnapshot state) { states.add(state); }
            @Override public void onError(String message) { errors.add(message); }
        })) {
            playback.setSilent(true);
            playback.load(original, "fixture", accompaniment);
            playback.setParameters(-2, 0.85);
            playback.setLoop(RATE / 2, 2 * RATE, 0.1, 0.8, 2);
            playback.play();
            var before = await(states, state -> state.state == PlaybackController.State.PLAYING
                    && state.positionFrames > RATE / 2);
            playback.toggleAccompaniment("other-track");
            playback.toggleAccompaniment("fixture");
            var switched = await(states, state -> state.accompanimentSelected);
            assertEquals(PlaybackController.State.PLAYING, switched.state);
            assertTrue(switched.positionFrames >= before.positionFrames);
            assertEquals(before.completedRounds, switched.completedRounds);
            assertEquals(before.loopStartFrames, switched.loopStartFrames);
            assertEquals(before.loopEndFrames, switched.loopEndFrames);
            assertEquals(-2, switched.semitones, 0.0);
            assertEquals(0.85, switched.speed, 0.0);

            var gap = await(states, state -> state.state == PlaybackController.State.WAITING);
            playback.toggleAccompaniment("fixture");
            var inGap = await(states, state -> !state.accompanimentSelected);
            assertEquals(PlaybackController.State.WAITING, inGap.state);
            assertEquals(1, inGap.completedRounds);
            assertEquals(gap.positionFrames, inGap.positionFrames);
            var complete = await(states, state -> state.state == PlaybackController.State.COMPLETE);
            assertEquals(2, complete.completedRounds);
            assertEquals(2 * RATE, complete.positionFrames);
            playback.unload();
            var unloaded = await(states, state -> state.state == PlaybackController.State.EMPTY);
            assertFalse(unloaded.accompanimentAvailable);
            assertEquals(0, unloaded.durationFrames);
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void mixRatioDuringPlayingAndGapPreservesLoopAndParameters() throws Exception {
        LinkedBlockingQueue<PlaybackController.StateSnapshot> states = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<String> errors = new LinkedBlockingQueue<>();
        try (var playback = new PlaybackController(new PlaybackController.Listener() {
            @Override public void onState(PlaybackController.StateSnapshot state) { states.add(state); }
            @Override public void onError(String message) { errors.add(message); }
        })) {
            playback.setSilent(true);
            playback.load(original, "fixture", accompaniment);
            playback.setParameters(-2, 0.85);
            playback.setLoop(RATE / 2, 2 * RATE, 0.1, 0.8, 2);
            playback.play();
            var before = await(states, state -> state.state == PlaybackController.State.PLAYING
                    && state.positionFrames > RATE / 2);
            playback.setAccompanimentMix("fixture", 0.70f);
            var mixed = await(states, state -> Math.abs(state.accompanimentMix - 0.70f) < 0.001f);
            assertEquals(PlaybackController.State.PLAYING, mixed.state);
            assertEquals(30, mixed.vocalPercent());
            assertTrue(mixed.positionFrames >= before.positionFrames);
            assertEquals(before.completedRounds, mixed.completedRounds);
            assertEquals(-2, mixed.semitones, 0.0);
            assertEquals(0.85, mixed.speed, 0.0);

            await(states, state -> state.state == PlaybackController.State.WAITING);
            playback.setAccompanimentMix("fixture", 0.50f);
            var inGap = await(states, state -> Math.abs(state.accompanimentMix - 0.50f) < 0.001f);
            assertEquals(PlaybackController.State.WAITING, inGap.state);
            assertEquals(50, inGap.vocalPercent());
            assertEquals(1, inGap.completedRounds);
            var complete = await(states, state -> state.state == PlaybackController.State.COMPLETE);
            assertEquals(2, complete.completedRounds);
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    private long originalInputFrames() {
        long engine = NativeEngine.open(original.getAbsolutePath());
        try {
            NativeEngine.configure(engine, 0, FRAMES, 0, 1);
            float[] output = new float[1024];
            while (NativeEngine.render(engine, output) != -1) { }
            long[] stats = new long[5];
            NativeEngine.stats(engine, stats);
            return stats[0];
        } finally {
            NativeEngine.close(engine);
        }
    }

    private static int renderTo(long engine, float[] output, int offset, int end) {
        float[] samples = new float[1024];
        while (offset < end) {
            int frames = NativeEngine.render(engine, samples);
            if (frames < 0) return offset;
            System.arraycopy(samples, 0, output, 2 * offset, 2 * frames);
            offset += frames;
        }
        return offset;
    }

    private static void assertTone(float[] output, int from, int expected, int other) {
        double signal = tone(output, from, expected);
        assertTrue("missing " + expected + " Hz", signal > 0.025);
        assertTrue("unexpected " + other + " Hz", tone(output, from, other) < signal / 10);
    }

    private static double tone(float[] output, int from, int frequency) {
        double sine = 0, cosine = 0;
        int length = RATE / 5;
        for (int i = 0; i < length; i++) {
            double phase = 2 * Math.PI * frequency * i / RATE;
            float value = output[2 * (from + i)];
            sine += value * Math.sin(phase);
            cosine += value * Math.cos(phase);
        }
        return 2 * Math.hypot(sine, cosine) / length;
    }

    private static PlaybackController.StateSnapshot await(
            LinkedBlockingQueue<PlaybackController.StateSnapshot> states,
            Predicate<PlaybackController.StateSnapshot> predicate) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            var last = states.poll(200, TimeUnit.MILLISECONDS);
            if (last != null && predicate.test(last)) return last;
        }
        throw new AssertionError("Timed out waiting for playback state");
    }

    private static final class Result<T> implements LibraryRepository.Callback<T> {
        private final CompletableFuture<T> future = new CompletableFuture<>();
        @Override public void onResult(T value) { future.complete(value); }
        @Override public void onError(String message) { future.completeExceptionally(new IllegalStateException(message)); }
        T get() throws Exception { return future.get(5, TimeUnit.SECONDS); }
    }

    private static final class TestRepository implements AutoCloseable {
        final LibraryRepository library;
        TestRepository(Context context) { library = new LibraryRepository(context); }
        @Override public void close() { library.close(); }
    }
}

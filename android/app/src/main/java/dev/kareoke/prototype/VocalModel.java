package dev.kareoke.prototype;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

final class VocalModel implements AutoCloseable {
    static final String VERSION = "htdemucs-v2";
    private static final String ASSET = "models/htdemucs.onnx";
    private static final String LEGACY_VERSION = "htdemucs-v1";
    private static final long MODEL_BYTES = 165_612_636;
    private static final int SEGMENT = 343_980;
    private static final long[] INPUT_SHAPE = {1, 2, SEGMENT};
    private static final long[] OUTPUT_SHAPE = {1, 4, 2, SEGMENT};
    private final ByteBuffer input = buffer(2 * SEGMENT * Float.BYTES);
    private final ByteBuffer output = buffer(8 * SEGMENT * Float.BYTES);
    private final OrtEnvironment environment;
    private final OrtSession session;

    VocalModel(Context context) throws IOException, OrtException {
        File model = materialize(context);
        environment = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setIntraOpNumThreads(threads);
            options.setInterOpNumThreads(1);
            options.setCPUArenaAllocator(false);
            options.setMemoryPatternOptimization(false);
            session = environment.createSession(model.getAbsolutePath(), options);
        }
    }

    void generate(AudioDecoder.Result original, File destination, BooleanSupplier canceled,
                  IntConsumer progress)
            throws IOException, OrtException {
        int capacityFrames = capacityFrames(original.sampleRate);
        ByteBuffer pcm = buffer(capacityFrames * original.channels * 2);
        long reader = NativeVocalSeparation.open(original.playableFile.getAbsolutePath());
        try (OnnxTensor modelInput = OnnxTensor.createTensor(environment, input.asFloatBuffer(), INPUT_SHAPE);
             OnnxTensor modelOutput = OnnxTensor.createTensor(environment, output.asFloatBuffer(), OUTPUT_SHAPE);
             SeparatedFlacWriter writer = new SeparatedFlacWriter(destination, original.sampleRate,
                     original.channels, canceled)) {
            Map<String, OnnxTensor> inputs = Collections.singletonMap("mix", modelInput);
            Map<String, OnnxTensor> outputs = Collections.singletonMap("stems", modelOutput);
            long framesWritten = 0;
            while (true) {
                checkCanceled(canceled);
                if (!NativeVocalSeparation.prepareDemucs(reader, input)) break;
                session.run(inputs, outputs).close();
                checkCanceled(canceled);
                int frames = NativeVocalSeparation.renderDemucs(reader, output, pcm);
                writer.write(pcm, frames);
                framesWritten += frames;
                progress.accept((int) Math.min(99, framesWritten * 100 / original.durationFrames));
            }
            writer.finish(original.durationFrames);
        } finally {
            NativeVocalSeparation.close(reader);
        }
    }

    private static File materialize(Context context) throws IOException {
        File destination = new File(context.getCodeCacheDir(), VERSION + ".onnx");
        if (destination.length() == MODEL_BYTES) return destination;
        File staging = new File(context.getCodeCacheDir(), VERSION + ".part");
        try (InputStream source = context.getAssets().open(ASSET)) {
            Files.copy(source, staging.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (staging.length() != MODEL_BYTES) throw new IOException("Invalid model asset length");
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(new File(context.getCodeCacheDir(), LEGACY_VERSION + ".onnx").toPath());
            Files.deleteIfExists(new File(context.getCodeCacheDir(), LEGACY_VERSION + ".part").toPath());
        } finally {
            Files.deleteIfExists(staging.toPath());
        }
        return destination;
    }

    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    static int capacityFrames(int sampleRate) {
        long frames = ((long) SEGMENT * sampleRate + 44_099) / 44_100;
        if (sampleRate <= 0 || frames > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Unsupported sample rate");
        return (int) frames;
    }

    private static void checkCanceled(BooleanSupplier canceled) {
        if (canceled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    @Override public void close() throws OrtException {
        session.close();
    }
}

package dev.kareoke.prototype;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

final class SeparatedFlacWriter implements AutoCloseable {
    private static final int FLAC_MARKER = 0x664c6143;
    private static final long MAX_SAMPLE_COUNT = (1L << 36) - 1;
    private final MediaCodec codec;
    private final RandomAccessFile file;
    private final int rate;
    private final int bytesPerFrame;
    private final BooleanSupplier canceled;
    private final MediaCodec.BufferInfo output = new MediaCodec.BufferInfo();
    private long framesSubmitted;
    private boolean wroteHeader;

    SeparatedFlacWriter(File destination, int rate, int channels, BooleanSupplier canceled)
            throws IOException {
        this.rate = rate;
        this.canceled = canceled;
        bytesPerFrame = channels * 2;
        file = new RandomAccessFile(destination, "rw");
        MediaCodec created = null;
        try {
            file.setLength(0);
            MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC,
                    rate, channels);
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            format.setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 4);
            created = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC);
            created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            created.start();
            codec = created;
        } catch (IOException | RuntimeException failure) {
            if (created != null) created.release();
            file.close();
            throw failure;
        }
    }

    void write(ByteBuffer pcm, int frames) throws IOException {
        pcm.position(0).limit(frames * bytesPerFrame);
        while (pcm.hasRemaining()) {
            int index = awaitInput();
            ByteBuffer input = codec.getInputBuffer(index);
            if (input == null) throw new IOException("FLAC encoder has no input buffer");
            input.clear();
            int bytes = Math.min(pcm.remaining(), input.remaining());
            bytes -= bytes % bytesPerFrame;
            if (bytes <= 0) throw new IOException("FLAC encoder input is too small");
            int oldLimit = pcm.limit();
            pcm.limit(pcm.position() + bytes);
            input.put(pcm);
            pcm.limit(oldLimit);
            codec.queueInputBuffer(index, 0, bytes, timestamp(), 0);
            framesSubmitted += bytes / bytesPerFrame;
            drain(0);
        }
    }

    void finish(long expectedFrames) throws IOException {
        codec.queueInputBuffer(awaitInput(), 0, 0, timestamp(), MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        while (!drain(10_000)) {
            checkCanceled();
            if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("FLAC encoder timed out");
        }
        if (!wroteHeader || framesSubmitted != expectedFrames || file.length() <= 42 ||
                framesSubmitted > MAX_SAMPLE_COUNT) throw new IOException("Invalid accompaniment length");

        // The streaming encoder may leave STREAMINFO's total sample count at zero.
        file.seek(18);
        long streamInfo = file.readLong();
        file.seek(18);
        file.writeLong((streamInfo & ~MAX_SAMPLE_COUNT) | framesSubmitted);
        file.getFD().sync();
    }

    private int awaitInput() throws IOException {
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            checkCanceled();
            int index = codec.dequeueInputBuffer(10_000);
            if (index >= 0) return index;
            drain(0);
        }
        throw new IOException("FLAC encoder input timed out");
    }

    private boolean drain(long timeoutUs) throws IOException {
        int index = codec.dequeueOutputBuffer(output, timeoutUs);
        while (index != MediaCodec.INFO_TRY_AGAIN_LATER) {
            checkCanceled();
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                ByteBuffer header = codec.getOutputFormat().getByteBuffer("csd-0");
                if (!wroteHeader && header != null) writeHeader(header);
            } else if (index >= 0) {
                try {
                    if (output.size > 0) {
                        ByteBuffer buffer = codec.getOutputBuffer(index);
                        if (buffer == null) throw new IOException("FLAC encoder has no output buffer");
                        buffer.limit(output.offset + output.size).position(output.offset);
                        if (!wroteHeader) writeHeader(buffer);
                        else if ((output.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) writeBytes(buffer);
                    }
                    if ((output.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
                } finally {
                    codec.releaseOutputBuffer(index, false);
                }
            }
            index = codec.dequeueOutputBuffer(output, 0);
        }
        return false;
    }

    private void writeHeader(ByteBuffer buffer) throws IOException {
        // STREAMINFO can arrive either as bare metadata or as a complete FLAC header.
        if (buffer.remaining() == 34) {
            file.writeInt(FLAC_MARKER);
            file.writeInt(0x80000022);
        } else if (buffer.remaining() < 42 ||
                buffer.duplicate().order(ByteOrder.BIG_ENDIAN).getInt(buffer.position()) != FLAC_MARKER) {
            throw new IOException("Invalid FLAC stream header");
        }
        writeBytes(buffer);
        wroteHeader = true;
    }

    private void writeBytes(ByteBuffer data) throws IOException {
        while (data.hasRemaining()) file.getChannel().write(data);
    }

    private long timestamp() {
        return framesSubmitted * 1_000_000L / rate;
    }

    private void checkCanceled() {
        if (canceled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    @Override public void close() throws IOException {
        try {
            codec.release();
        } finally {
            file.close();
        }
    }
}

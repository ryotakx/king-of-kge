package dev.kareoke.prototype;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;

/**
 * Resolves a supported source file to a path that the native engine can read.
 * FLAC and PCM WAV are read directly. MP3/AAC-LC/M4A are completely decoded to
 * a private PCM WAV cache so import validation and playback share one result.
 */
final class AudioDecoder {
    private static final long MAX_DECODED_BYTES = 1024L * 1024 * 1024;

    static final class Result {
        final File playableFile;
        final String format;
        final int sampleRate;
        final int channels;
        final long durationFrames;

        Result(File playableFile, String format, int sampleRate, int channels,
               long durationFrames) {
            this.playableFile = playableFile;
            this.format = format;
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.durationFrames = durationFrames;
        }
    }

    private AudioDecoder() {}

    static Result prepare(File source, File cacheDirectory, String contentId)
            throws IOException {
        String format = sniffFormat(source);
        if ("flac".equals(format) || "wav".equals(format)) {
            Metadata metadata = nativeMetadata(source);
            return new Result(source, format, metadata.sampleRate,
                    metadata.channels, metadata.durationFrames);
        }
        if (!cacheDirectory.isDirectory() && !cacheDirectory.mkdirs())
            throw new IOException(LocaleUtil.appStr(R.string.err_cache_dir_failed, "Unable to create decode cache directory"));
        File cache = cacheFile(cacheDirectory, contentId);
        if (cache.isFile()) {
            try {
                Metadata metadata = nativeMetadata(cache);
                return new Result(cache, format, metadata.sampleRate,
                        metadata.channels, metadata.durationFrames);
            } catch (RuntimeException invalidCache) {
                if (!cache.delete()) cache.deleteOnExit();
            }
        }
        File partial = File.createTempFile(contentId + "-", ".decoded.wav.part", cacheDirectory);
        try {
            Decoded decoded = decodeToWav(source, partial);
            fsync(partial);
            Log.i("AudioDecoder", "decoded source=" + source.getName() +
                    " rate=" + decoded.sampleRate + " channels=" + decoded.channels +
                    " bytes=" + partial.length() + " header=" + headerHex(partial));
            Metadata metadata = nativeMetadata(partial);
            if (metadata.sampleRate != decoded.sampleRate ||
                    metadata.channels != decoded.channels) {
                throw new IOException(LocaleUtil.appStr(R.string.err_decode_mismatch, "Decoded audio format mismatch"));
            }
            move(partial, cache);
            return new Result(cache, format, metadata.sampleRate,
                    metadata.channels, metadata.durationFrames);
        } finally {
            if (partial.exists() && !partial.delete()) partial.deleteOnExit();
        }
    }

    static File cacheFile(File cacheDirectory, String contentId) {
        return new File(cacheDirectory, contentId + ".decoded.wav");
    }

    static String sniffFormat(File file) throws IOException {
        byte[] header = new byte[16];
        int count;
        try (FileInputStream input = new FileInputStream(file)) {
            count = input.read(header);
        }
        if (count >= 4 && header[0] == 'f' && header[1] == 'L' &&
                header[2] == 'a' && header[3] == 'C') return "flac";
        if (count >= 12 && header[0] == 'R' && header[1] == 'I' &&
                header[2] == 'F' && header[3] == 'F' &&
                header[8] == 'W' && header[9] == 'A' &&
                header[10] == 'V' && header[11] == 'E') return "wav";
        if (count >= 4 && header[0] == 'I' && header[1] == 'D' &&
                header[2] == '3') return "mp3";
        if (count >= 12 && header[4] == 'f' && header[5] == 't' &&
                header[6] == 'y' && header[7] == 'p') return "m4a";
        if (count >= 2 && (header[0] & 0xff) == 0xff &&
                ((header[1] & 0xf6) == 0xf0)) return "aac";
        if (count >= 2 && (header[0] & 0xff) == 0xff &&
                ((header[1] & 0xe0) == 0xe0)) return "mp3";
        throw new IOException(LocaleUtil.appStr(R.string.err_unsupported_audio_format,
                "Unsupported format (FLAC, MP3, AAC-LC/M4A, or PCM WAV only)"));
    }

    private static Decoded decodeToWav(File source, File destination)
            throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try (SampleWriter writer = new SampleWriter(destination)) {
            extractor.setDataSource(source.getAbsolutePath());
            int audioTrack = selectAudioTrack(extractor);
            MediaFormat inputFormat = extractor.getTrackFormat(audioTrack);
            String mime = inputFormat.getString(MediaFormat.KEY_MIME);
            if (mime == null || !mime.startsWith("audio/"))
                throw new IOException(LocaleUtil.appStr(R.string.err_no_decodable_track, "No decodable audio track in file"));
            extractor.selectTrack(audioTrack);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(inputFormat, null, null, 0);
            codec.start();

            int sampleRate = inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
            int channels = inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
            int pcmEncoding = MediaCodecInfoCompat.PCM_16BIT;
            boolean inputDone = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
            while (System.nanoTime() < deadline) {
                if (!inputDone) {
                    int inputIndex = codec.dequeueInputBuffer(10_000);
                    if (inputIndex >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(inputIndex);
                        if (buffer == null) throw new IOException(LocaleUtil.appStr(R.string.err_decoder_input_empty, "Decoder input buffer unavailable"));
                        int size = extractor.readSampleData(buffer, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long timeUs = Math.max(0, extractor.getSampleTime());
                            codec.queueInputBuffer(inputIndex, 0, size, timeUs, 0);
                            extractor.advance();
                        }
                    }
                }

                int outputIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat output = codec.getOutputFormat();
                    sampleRate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (output.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        pcmEncoding = output.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    writer.configure(sampleRate, channels);
                } else if (outputIndex >= 0) {
                    ByteBuffer buffer = codec.getOutputBuffer(outputIndex);
                    if (buffer != null && info.size > 0 &&
                            (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (!writer.configured()) writer.configure(sampleRate, channels);
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        writer.write(buffer, pcmEncoding);
                    }
                    codec.releaseOutputBuffer(outputIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        writer.finish();
                        return new Decoded(sampleRate, channels);
                    }
                }
            }
            throw new IOException(LocaleUtil.appStr(R.string.err_decode_timeout, "Audio decode timed out"));
        } catch (IllegalArgumentException error) {
            throw new IOException(LocaleUtil.appStr(R.string.err_codec_unsupported_fmt, "Unsupported audio codec: %s", safeMessage(error)), error);
        } catch (MediaCodec.CodecException error) {
            throw new IOException(LocaleUtil.appStr(R.string.err_decode_failed_fmt, "Audio decode failed: %s", safeMessage(error)), error);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (IllegalStateException ignored) { }
                codec.release();
            }
            extractor.release();
        }
    }

    private static int selectAudioTrack(MediaExtractor extractor) throws IOException {
        for (int index = 0; index < extractor.getTrackCount(); index++) {
            String mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) return index;
        }
        throw new IOException(LocaleUtil.appStr(R.string.err_no_audio_track, "No audio track in file"));
    }

    private static Metadata nativeMetadata(File file) {
        long handle = NativeEngine.open(file.getAbsolutePath());
        try {
            int sampleRate = NativeEngine.rate(handle);
            int channels = NativeEngine.channels(handle);
            long frames = NativeEngine.totalFrames(handle);
            if (sampleRate <= 0 || channels < 1 || channels > 2 || frames <= 0)
                throw new IllegalStateException(LocaleUtil.appStr(R.string.err_audio_invalid_format, "Invalid audio format"));
            return new Metadata(sampleRate, channels, frames);
        } finally {
            NativeEngine.close(handle);
        }
    }

    private static void fsync(File file) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file, true)) {
            output.getFD().sync();
        }
    }

    private static String headerHex(File file) throws IOException {
        byte[] bytes = new byte[44];
        try (FileInputStream input = new FileInputStream(file)) {
            int count = input.read(bytes);
            if (count <= 0) return "";
            StringBuilder text = new StringBuilder(count * 2);
            for (int index = 0; index < count; index++) {
                text.append(String.format(java.util.Locale.ROOT, "%02x", bytes[index]));
            }
            return text.toString();
        }
    }

    private static void move(File source, File destination) throws IOException {
        try {
            Files.move(source.toPath(), destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(source.toPath(), destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String safeMessage(Exception error) {
        String message = error.getMessage();
        return message == null || message.isBlank()
                ? error.getClass().getSimpleName() : message;
    }

    private static final class Metadata {
        final int sampleRate;
        final int channels;
        final long durationFrames;

        Metadata(int sampleRate, int channels, long durationFrames) {
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.durationFrames = durationFrames;
        }
    }

    private static final class Decoded {
        final int sampleRate;
        final int channels;

        Decoded(int sampleRate, int channels) {
            this.sampleRate = sampleRate;
            this.channels = channels;
        }
    }

    static final class MediaCodecInfoCompat {
        static final int PCM_16BIT = 2;
        static final int PCM_8BIT = 3;
        static final int PCM_FLOAT = 4;
        static final int PCM_24BIT_PACKED = 21;
        static final int PCM_32BIT = 22;
    }

    static final class SampleWriter implements java.io.Closeable {
        private final RandomAccessFile output;
        private boolean configured;
        private boolean closed;
        private int sampleRate;
        private int channels;
        private long dataBytes;

        SampleWriter(File file) throws IOException {
            output = new RandomAccessFile(file, "rw");
            output.setLength(0);
            output.write(new byte[44]);
        }

        boolean configured() {
            return configured;
        }

        void configure(int newSampleRate, int newChannels) throws IOException {
            if (newChannels > 2) throw new IOException(LocaleUtil.appStr(R.string.err_channels_unsupported, "Only mono or stereo audio is supported"));
            if (newSampleRate <= 0 || newChannels < 1) return;
            if (configured && dataBytes > 0) return;
            sampleRate = newSampleRate;
            channels = newChannels;
            configured = true;
            output.seek(44);
        }

        void write(ByteBuffer source, int encoding) throws IOException {
            ByteBuffer input = source.slice().order(ByteOrder.nativeOrder());
            if (encoding == MediaCodecInfoCompat.PCM_FLOAT) {
                int samples = input.remaining() / 4;
                ByteBuffer converted = ByteBuffer.allocate(samples * 2)
                        .order(ByteOrder.LITTLE_ENDIAN);
                for (int index = 0; index < samples; index++) {
                    float value = Math.max(-1f, Math.min(1f, input.getFloat()));
                    converted.putShort((short) Math.round(value * 32767.0));
                }
                writeBytes(converted.array());
            } else if (encoding == MediaCodecInfoCompat.PCM_8BIT) {
                byte[] converted = new byte[input.remaining() * 2];
                int index = 0;
                while (input.hasRemaining()) {
                    short value = (short) (((input.get() & 0xff) - 128) << 8);
                    converted[index++] = (byte) value;
                    converted[index++] = (byte) (value >> 8);
                }
                writeBytes(converted);
            } else if (encoding == MediaCodecInfoCompat.PCM_16BIT) {
                byte[] bytes = new byte[input.remaining()];
                input.get(bytes);
                writeBytes(bytes);
            } else if (encoding == MediaCodecInfoCompat.PCM_24BIT_PACKED) {
                int samples = input.remaining() / 3;
                byte[] converted = new byte[samples * 2];
                for (int index = 0; index < samples; index++) {
                    input.get(); // drop lowest 8 bits (24-bit LE packed)
                    converted[index * 2] = input.get();
                    converted[index * 2 + 1] = input.get();
                }
                writeBytes(converted);
            } else if (encoding == MediaCodecInfoCompat.PCM_32BIT) {
                int samples = input.remaining() / 4;
                ByteBuffer converted = ByteBuffer.allocate(samples * 2)
                        .order(ByteOrder.LITTLE_ENDIAN);
                for (int index = 0; index < samples; index++) {
                    converted.putShort((short) (input.getInt() >> 16));
                }
                writeBytes(converted.array());
            } else {
                throw new IOException(LocaleUtil.appStr(R.string.err_pcm_unsupported_fmt, "Unsupported PCM sample format: %d", encoding));
            }
        }

        private void writeBytes(byte[] bytes) throws IOException {
            if (dataBytes + bytes.length > MAX_DECODED_BYTES)
                throw new IOException(LocaleUtil.appStr(R.string.err_decoded_exceeds_limit, "Decoded audio exceeds cache size limit"));
            output.write(bytes);
            dataBytes += bytes.length;
        }

        void finish() throws IOException {
            if (!configured) throw new IOException(LocaleUtil.appStr(R.string.err_decoder_no_output, "Decoder produced no audio output"));
            long fileSize = 44 + dataBytes;
            output.seek(0);
            output.write("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            writeLe32(output, fileSize - 8);
            output.write("WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            writeLe32(output, 16);
            writeLe16(output, 1);
            writeLe16(output, channels);
            writeLe32(output, sampleRate);
            int blockAlign = channels * 2;
            writeLe32(output, sampleRate * blockAlign);
            writeLe16(output, blockAlign);
            writeLe16(output, 16);
            output.write("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            writeLe32(output, dataBytes);
            output.getFD().sync();
            close();
        }

        @Override public void close() throws IOException {
            if (!closed) {
                closed = true;
                output.close();
            }
        }

        private static void writeLe16(RandomAccessFile output, int value)
                throws IOException {
            output.write(value & 0xff);
            output.write((value >> 8) & 0xff);
        }

        private static void writeLe32(RandomAccessFile output, long value)
                throws IOException {
            output.write((int) value & 0xff);
            output.write((int) (value >> 8) & 0xff);
            output.write((int) (value >> 16) & 0xff);
            output.write((int) (value >> 24) & 0xff);
        }
    }
}

#pragma once

#include <rubberband/RubberBandStretcher.h>
#include "dr_flac.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <stdio.h>
#include <string>
#include <vector>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

static inline std::wstring utf8ToWide(const char* path) {
    if (!path || !path[0]) return std::wstring();
    int len = MultiByteToWideChar(CP_UTF8, 0, path, -1, nullptr, 0);
    if (len <= 0) return std::wstring();
    std::wstring wide(static_cast<size_t>(len), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, path, -1, wide.data(), len);
    if (!wide.empty() && wide.back() == L'\0') wide.pop_back();
    return wide;
}

static inline FILE* openFileReadBinary(const char* path) {
    std::wstring wide = utf8ToWide(path);
    if (wide.empty()) return nullptr;
    return _wfopen(wide.c_str(), L"rb");
}

static inline drflac* openFlacFile(const char* path) {
    std::wstring wide = utf8ToWide(path);
    if (wide.empty()) return nullptr;
    return drflac_open_file_w(wide.c_str(), nullptr);
}

static inline bool seekFile64(FILE* file, int64_t offset, int origin) {
    return _fseeki64(file, static_cast<long long>(offset), origin) == 0;
}

static inline int64_t tellFile64(FILE* file) {
    return static_cast<int64_t>(_ftelli64(file));
}
#else
static inline FILE* openFileReadBinary(const char* path) {
    return std::fopen(path, "rb");
}

static inline drflac* openFlacFile(const char* path) {
    return drflac_open_file(path, nullptr);
}

static inline bool seekFile64(FILE* file, int64_t offset, int origin) {
    return fseeko(file, static_cast<off_t>(offset), origin) == 0;
}

static inline int64_t tellFile64(FILE* file) {
    return static_cast<int64_t>(ftello(file));
}
#endif

using RubberBand::RubberBandStretcher;
constexpr size_t BLOCK = 512;

static inline float softClip(float x) {
    const float ax = std::fabs(x);
    if (ax <= 0.95f) return x;
    const float shaped = 0.95f + 0.05f * std::tanh((ax - 0.95f) / 0.05f);
    return x < 0.0f ? -shaped : shaped;
}

static uint16_t readLe16(const unsigned char* bytes) {
    return static_cast<uint16_t>(bytes[0] | (bytes[1] << 8));
}

static uint32_t readLe32(const unsigned char* bytes) {
    return static_cast<uint32_t>(bytes[0]) |
           (static_cast<uint32_t>(bytes[1]) << 8) |
           (static_cast<uint32_t>(bytes[2]) << 16) |
           (static_cast<uint32_t>(bytes[3]) << 24);
}

struct AccompanimentSource {
    std::unique_ptr<drflac, decltype(&drflac_close)> file;
    uint64_t cursor = 0;

    AccompanimentSource(const char* path, int rate, int channels, uint64_t frames)
            : file(openFlacFile(path), drflac_close) {
        if (!file) throw std::runtime_error("Cannot open accompaniment FLAC");
        if (file->sampleRate != rate || file->channels != channels ||
                file->totalPCMFrameCount != frames)
            throw std::runtime_error("Accompaniment format or frame count differs");
    }

    bool read(uint64_t frame, uint64_t count, float* samples) {
        if (frame != cursor && !drflac_seek_to_pcm_frame(file.get(), frame)) return false;
        uint64_t decoded = drflac_read_pcm_frames_f32(file.get(), count, samples);
        cursor = frame + decoded;
        return decoded == count;
    }

    void validate() {
        std::array<float, BLOCK * 2> samples;
        const uint64_t end = file->totalPCMFrameCount;
        while (cursor < end) {
            if (!read(cursor, std::min<uint64_t>(BLOCK, end - cursor), samples.data()))
                throw std::runtime_error("Accompaniment FLAC is truncated or damaged");
        }
    }
};

struct Engine {
    enum class SourceKind { Flac, Wav };

    drflac* flac = nullptr;
    FILE* wav = nullptr;
    SourceKind kind = SourceKind::Flac;
    int sampleRate = 0;
    int sourceChannels = 1;
    uint64_t totalPCMFrames = 0;
    uint64_t wavDataOffset = 0;
    uint64_t wavCursor = 0;
    uint32_t blockAlign = 0;
    int bitsPerSample = 0;
    bool wavFloat = false;
    std::unique_ptr<RubberBandStretcher> dsp;
    std::unique_ptr<AccompanimentSource> accompaniment;
    std::unique_ptr<AccompanimentSource> previousAccompaniment;
    std::array<float, BLOCK * 2> accompanimentInput;
    std::array<float, BLOCK * 2> previousAccompanimentInput;
    std::vector<unsigned char> wavReadBuffer;
    int replacementFrames = 0;
    int accompanimentFadeFrames = 1;
    float currentAccompanimentMix = 0.0f;
    std::atomic<float> targetAccompanimentMix{0.0f};
    std::atomic<bool> targetVocalSolo{false};
    float currentVocalSolo = 0.0f;
    std::array<double, 2> soloNum{0.0, 0.0};
    std::array<double, 2> soloDen{0.0, 0.0};
    std::array<float, 2> soloGain{1.0f, 1.0f};
    std::array<float, 2> currentSoloGain{1.0f, 1.0f};
    std::mutex paramMutex;
    double pendingSemitones = 0.0;
    double pendingSpeed = 1.0;
    std::atomic<bool> pitchSpeedDirty{false};
    std::vector<float> input, left, right, outLeft, outRight, interleaved;
    size_t pad = 0, delay = 0;
    uint64_t sourceStart = 0, sourceEnd = 0, sourceCursor = 0;
    uint64_t inputFrames = 0, outputFrames = 0;
    uint64_t processNanos = 0, maxProcessNanos = 0, decodeNanos = 0;
    bool configured = false, finalSent = false, finished = false;

    explicit Engine(const char* path) {
        unsigned char magic[12] = {};
        FILE* probe = openFileReadBinary(path);
        if (!probe) throw std::runtime_error("Cannot open audio file");
        size_t got = std::fread(magic, 1, sizeof(magic), probe);
        std::fclose(probe);
        if (got < 4) throw std::runtime_error("Audio file is empty");

        if (std::memcmp(magic, "fLaC", 4) == 0) {
            kind = SourceKind::Flac;
            flac = openFlacFile(path);
            if (!flac) throw std::runtime_error("Cannot open FLAC");
            sampleRate = static_cast<int>(flac->sampleRate);
            sourceChannels = static_cast<int>(flac->channels);
            totalPCMFrames = flac->totalPCMFrameCount;
        } else if (got == 12 && std::memcmp(magic, "RIFF", 4) == 0 &&
                   std::memcmp(magic + 8, "WAVE", 4) == 0) {
            kind = SourceKind::Wav;
            try {
                openWav(path);
            } catch (...) {
                closeSource();
                throw;
            }
        } else {
            throw std::runtime_error("Unsupported audio container");
        }

        if (sourceChannels < 1 || sourceChannels > 2 ||
            sampleRate < 22050 || sampleRate > 192000 || totalPCMFrames == 0) {
            closeSource();
            throw std::runtime_error("Unsupported audio format or unknown length");
        }
        input.resize(BLOCK * sourceChannels);
        left.resize(BLOCK);
        right.resize(BLOCK);
        outLeft.resize(BLOCK);
        outRight.resize(BLOCK);
        interleaved.resize(BLOCK * 2);
        accompanimentFadeFrames = (sampleRate + 20) / 40;
    }

    ~Engine() { closeSource(); }

    void closeSource() {
        if (flac) {
            drflac_close(flac);
            flac = nullptr;
        }
        if (wav) {
            std::fclose(wav);
            wav = nullptr;
        }
    }

    void openWav(const char* path) {
        wav = openFileReadBinary(path);
        if (!wav) throw std::runtime_error("Cannot open WAV");
        unsigned char header[12];
        if (std::fread(header, 1, sizeof(header), wav) != sizeof(header) ||
            std::memcmp(header, "RIFF", 4) != 0 ||
            std::memcmp(header + 8, "WAVE", 4) != 0) {
            throw std::runtime_error("Invalid WAV header");
        }
        uint16_t format = 0;
        uint32_t dataSize = 0;
        while (true) {
            unsigned char chunk[8];
            if (std::fread(chunk, 1, sizeof(chunk), wav) != sizeof(chunk))
                throw std::runtime_error("WAV has no data chunk");
            uint32_t size = readLe32(chunk + 4);
            if (std::memcmp(chunk, "fmt ", 4) == 0) {
                if (size < 16 || size > 4096)
                    throw std::runtime_error("Invalid WAV fmt chunk");
                std::vector<unsigned char> bytes(size);
                if (std::fread(bytes.data(), 1, size, wav) != size)
                    throw std::runtime_error("Truncated WAV fmt chunk");
                format = readLe16(bytes.data());
                sourceChannels = readLe16(bytes.data() + 2);
                sampleRate = static_cast<int>(readLe32(bytes.data() + 4));
                blockAlign = readLe16(bytes.data() + 12);
                bitsPerSample = readLe16(bytes.data() + 14);
                if (format == 0xfffe && size >= 26) {
                    format = readLe16(bytes.data() + 24);
                }
                if (size & 1U) seekFile64(wav, 1, SEEK_CUR);
            } else if (std::memcmp(chunk, "data", 4) == 0) {
                int64_t offset = tellFile64(wav);
                if (offset < 0) throw std::runtime_error("Cannot determine WAV data offset");
                wavDataOffset = static_cast<uint64_t>(offset);
                dataSize = size;
                break;
            } else {
                if (size > 128U * 1024U * 1024U)
                    throw std::runtime_error("WAV chunk is too large");
                if (!seekFile64(wav, static_cast<int64_t>(size) + (size & 1U), SEEK_CUR))
                    throw std::runtime_error("Truncated WAV chunk");
            }
        }
        if (blockAlign == 0 || sourceChannels < 1)
            throw std::runtime_error("Invalid WAV layout");
        if (format == 1) {
            wavFloat = false;
            if (bitsPerSample != 8 && bitsPerSample != 16 &&
                bitsPerSample != 24 && bitsPerSample != 32)
                throw std::runtime_error("Unsupported PCM WAV width");
        } else if (format == 3) {
            wavFloat = true;
            if (bitsPerSample != 32 && bitsPerSample != 64)
                throw std::runtime_error("Unsupported float WAV width");
        } else {
            throw std::runtime_error("Compressed WAV is not supported");
        }
        uint32_t expectedAlign = static_cast<uint32_t>(sourceChannels) *
                                 static_cast<uint32_t>(bitsPerSample / 8);
        if (blockAlign != expectedAlign)
            throw std::runtime_error("Unsupported WAV block alignment");
        seekFile64(wav, 0, SEEK_END);
        int64_t end = tellFile64(wav);
        uint64_t fileBytesAfterData = (end > 0 && static_cast<uint64_t>(end) > wavDataOffset)
                ? static_cast<uint64_t>(end) - wavDataOffset
                : 0;
        uint64_t payloadBytes = (dataSize == 0xffffffffU)
                ? fileBytesAfterData
                : std::min<uint64_t>(dataSize, fileBytesAfterData);
        seekFile64(wav, static_cast<int64_t>(wavDataOffset), SEEK_SET);
        wavCursor = 0;
        wavReadBuffer.resize(BLOCK * blockAlign);
        totalPCMFrames = payloadBytes / blockAlign;
    }

    uint64_t readFrames(float* destination, uint64_t requested) {
        if (kind == SourceKind::Flac) {
            return drflac_read_pcm_frames_f32(flac, requested, destination);
        }
        if (sourceCursor != wavCursor) {
            if (!seekFile64(wav,
                            static_cast<int64_t>(wavDataOffset + sourceCursor * blockAlign),
                            SEEK_SET)) return 0;
            wavCursor = sourceCursor;
        }
        size_t needed = static_cast<size_t>(requested) * blockAlign;
        if (wavReadBuffer.size() < needed) wavReadBuffer.resize(needed);
        size_t count = std::fread(wavReadBuffer.data(), blockAlign, requested, wav);
        wavCursor += count;
        int bytesPerSample = bitsPerSample / 8;
        for (size_t frame = 0; frame < count; ++frame) {
            for (int channel = 0; channel < sourceChannels; ++channel) {
                const unsigned char* sample =
                        wavReadBuffer.data() + frame * blockAlign + channel * bytesPerSample;
                float value;
                if (wavFloat && bitsPerSample == 32) {
                    uint32_t raw = readLe32(sample);
                    std::memcpy(&value, &raw, sizeof(value));
                } else if (wavFloat && bitsPerSample == 64) {
                    uint64_t raw = static_cast<uint64_t>(readLe32(sample)) |
                                   (static_cast<uint64_t>(readLe32(sample + 4)) << 32);
                    double wide;
                    std::memcpy(&wide, &raw, sizeof(wide));
                    value = static_cast<float>(wide);
                } else if (bitsPerSample == 8) {
                    value = (static_cast<int>(sample[0]) - 128) / 128.0f;
                } else if (bitsPerSample == 16) {
                    value = static_cast<int16_t>(readLe16(sample)) / 32768.0f;
                } else if (bitsPerSample == 24) {
                    int32_t raw = static_cast<int32_t>(sample[0]) |
                                  (static_cast<int32_t>(sample[1]) << 8) |
                                  (static_cast<int32_t>(sample[2]) << 16);
                    if (raw & 0x800000) raw |= ~0xffffff;
                    value = raw / 8388608.0f;
                } else {
                    int32_t raw;
                    uint32_t bits = readLe32(sample);
                    std::memcpy(&raw, &bits, sizeof(raw));
                    value = raw / 2147483648.0f;
                }
                destination[frame * sourceChannels + channel] = value;
            }
        }
        return count;
    }

    bool seek(uint64_t frame) {
        if (kind == SourceKind::Flac)
            return drflac_seek_to_pcm_frame(flac, frame);
        if (!seekFile64(wav,
                        static_cast<int64_t>(wavDataOffset + frame * blockAlign),
                        SEEK_SET)) return false;
        wavCursor = frame;
        return true;
    }

    void resetSoloEstimator() {
        soloNum = {0.0, 0.0};
        soloDen = {0.0, 0.0};
        soloGain = {1.0f, 1.0f};
        currentSoloGain = {1.0f, 1.0f};
    }

    void setAccompanimentMix(float mix) {
        if (!accompaniment || !std::isfinite(mix)) {
            targetAccompanimentMix.store(0.0f, std::memory_order_relaxed);
            return;
        }
        targetAccompanimentMix.store(std::clamp(mix, 0.0f, 1.0f), std::memory_order_relaxed);
    }

    void setVocalSolo(bool enabled) {
        if (!accompaniment) {
            targetVocalSolo.store(false, std::memory_order_relaxed);
            return;
        }
        targetVocalSolo.store(enabled, std::memory_order_relaxed);
    }

    void attachAccompaniment(const char* path) {
        auto next = std::make_unique<AccompanimentSource>(
                path, sampleRate, sourceChannels, totalPCMFrames);
        if (accompaniment && (currentAccompanimentMix > 0.0f || currentVocalSolo > 0.0f)) {
            previousAccompaniment = std::move(accompaniment);
            replacementFrames = 0;
        } else {
            previousAccompaniment.reset();
        }
        accompaniment = std::move(next);
        resetSoloEstimator();
    }

    void mixAccompaniment(size_t count) {
        const float targetMix = targetAccompanimentMix.load(std::memory_order_relaxed);
        const bool soloEnabled = targetVocalSolo.load(std::memory_order_relaxed);
        if (!accompaniment || count == 0 ||
                (targetMix <= 0.0f && currentAccompanimentMix <= 0.0f &&
                 !soloEnabled && currentVocalSolo <= 0.0f)) return;
        if (!accompaniment->read(sourceCursor, count, accompanimentInput.data())) {
            accompaniment.reset();
            targetAccompanimentMix.store(0.0f, std::memory_order_relaxed);
            currentAccompanimentMix = 0.0f;
            targetVocalSolo.store(false, std::memory_order_relaxed);
            currentVocalSolo = 0.0f;
            return;
        }
        if (previousAccompaniment &&
                !previousAccompaniment->read(sourceCursor, count, previousAccompanimentInput.data()))
            previousAccompaniment.reset();
        if (!previousAccompaniment) {
            const double blockAlpha = std::min(
                    0.25, static_cast<double>(count) / std::max(1.0, sampleRate * 0.6));
            for (int channel = 0; channel < sourceChannels; ++channel) {
                double xa = 0.0;
                double aa = 0.0;
                for (size_t frame = 0; frame < count; ++frame) {
                    const size_t sample = frame * sourceChannels + channel;
                    const double orig = input[sample];
                    const double acc = accompanimentInput[sample];
                    xa += orig * acc;
                    aa += acc * acc;
                }
                if (aa >= 1e-6 * static_cast<double>(count)) {
                    soloNum[channel] = soloNum[channel] * (1.0 - blockAlpha) + xa;
                    soloDen[channel] = soloDen[channel] * (1.0 - blockAlpha) + aa;
                    if (soloDen[channel] > 1e-6) {
                        const float estimated = static_cast<float>(soloNum[channel] / soloDen[channel]);
                        soloGain[channel] = std::clamp(estimated, 0.5f, 1.8f);
                    }
                }
            }
        }
        const float fadeStep = 1.0f / static_cast<float>(std::max(1, accompanimentFadeFrames));
        const float targetSolo = soloEnabled ? 1.0f : 0.0f;
        for (size_t frame = 0; frame < count; ++frame) {
            if (currentAccompanimentMix < targetMix) {
                currentAccompanimentMix = std::min(targetMix, currentAccompanimentMix + fadeStep);
            } else if (currentAccompanimentMix > targetMix) {
                currentAccompanimentMix = std::max(targetMix, currentAccompanimentMix - fadeStep);
            }
            if (currentVocalSolo < targetSolo) {
                currentVocalSolo = std::min(targetSolo, currentVocalSolo + fadeStep);
            } else if (currentVocalSolo > targetSolo) {
                currentVocalSolo = std::max(targetSolo, currentVocalSolo - fadeStep);
            }
            const float mix = currentAccompanimentMix;
            const float soloWeight = currentVocalSolo;
            const float replacement = previousAccompaniment
                    ? std::min(1.0f, static_cast<float>(++replacementFrames) / accompanimentFadeFrames)
                    : 1.0f;
            for (int channel = 0; channel < sourceChannels; ++channel) {
                if (currentSoloGain[channel] < soloGain[channel]) {
                    currentSoloGain[channel] = std::min(soloGain[channel], currentSoloGain[channel] + fadeStep);
                } else if (currentSoloGain[channel] > soloGain[channel]) {
                    currentSoloGain[channel] = std::max(soloGain[channel], currentSoloGain[channel] - fadeStep);
                }
                const size_t sample = frame * sourceChannels + channel;
                const float orig = input[sample];
                const float next = accompanimentInput[sample];
                const float old = previousAccompaniment ? previousAccompanimentInput[sample] : next;
                const float accEff = old + replacement * (next - old);
                const float mixed = orig + mix * (accEff - orig);
                if (soloWeight > 0.0f) {
                    const float soloSignal = orig - currentSoloGain[channel] * accEff;
                    input[sample] = mixed + soloWeight * (soloSignal - mixed);
                } else {
                    input[sample] = mixed;
                }
            }
        }
        if (replacementFrames >= accompanimentFadeFrames) previousAccompaniment.reset();
    }

    void setPitchAndSpeed(double semitones, double speed) {
        if (!std::isfinite(speed) || speed < 0.5 || speed > 1.25 ||
            !std::isfinite(semitones) || semitones < -6.0 || semitones > 6.0) {
            throw std::runtime_error("invalid DSP parameters");
        }
        std::lock_guard<std::mutex> lock(paramMutex);
        pendingSemitones = semitones;
        pendingSpeed = speed;
        pitchSpeedDirty.store(true, std::memory_order_release);
    }

    void configure(uint64_t start, uint64_t end, double semitones, double speed) {
        if (!std::isfinite(speed) || speed < 0.5 || speed > 1.25 ||
            !std::isfinite(semitones) || semitones < -6 || semitones > 6 ||
            start >= end || end > totalPCMFrames) {
            throw std::runtime_error("invalid source range or DSP parameters");
        }
        int flags = RubberBandStretcher::OptionProcessRealTime |
                    RubberBandStretcher::OptionEngineFiner |
                    RubberBandStretcher::OptionChannelsTogether |
                    RubberBandStretcher::OptionWindowShort |
                    RubberBandStretcher::OptionPitchHighConsistency |
                    RubberBandStretcher::OptionFormantPreserved;
        auto next = std::make_unique<RubberBandStretcher>(
                sampleRate, 2, flags, 1.0 / speed,
                std::pow(2.0, semitones / 12.0));
        next->setMaxProcessSize(BLOCK);
        if (!seek(start)) throw std::runtime_error("Cannot seek audio source");
        dsp = std::move(next);
        {
            std::lock_guard<std::mutex> lock(paramMutex);
            pendingSemitones = semitones;
            pendingSpeed = speed;
            pitchSpeedDirty.store(false, std::memory_order_release);
        }
        sourceStart = sourceCursor = start;
        sourceEnd = end;
        currentAccompanimentMix = accompaniment
                ? targetAccompanimentMix.load(std::memory_order_relaxed) : 0.0f;
        currentVocalSolo = (accompaniment && targetVocalSolo.load(std::memory_order_relaxed))
                ? 1.0f : 0.0f;
        previousAccompaniment.reset();
        resetSoloEstimator();
        inputFrames = outputFrames = 0;
        processNanos = maxProcessNanos = decodeNanos = 0;
        pad = dsp->getPreferredStartPad();
        delay = dsp->getStartDelay();
        configured = true;
        finalSent = finished = false;
    }

    int render(float* output) {
        if (!configured) throw std::runtime_error("DSP is not configured");
        if (finished) return -1;
        if (pitchSpeedDirty.exchange(false, std::memory_order_acquire)) {
            double semitones = 0.0;
            double speed = 1.0;
            {
                std::lock_guard<std::mutex> lock(paramMutex);
                semitones = pendingSemitones;
                speed = pendingSpeed;
            }
            dsp->setTimeRatio(1.0 / speed);
            dsp->setPitchScale(std::pow(2.0, semitones / 12.0));
        }
        while (true) {
            int available = dsp->available();
            if (available > 0) {
                size_t n = std::min<size_t>(BLOCK, static_cast<size_t>(available));
                float* ptrs[] = {outLeft.data(), outRight.data()};
                n = dsp->retrieve(ptrs, n);
                outputFrames += n;
                size_t skip = std::min(delay, n);
                delay -= skip;
                size_t keep = n - skip;
                for (size_t i = 0; i < keep; ++i) {
                    interleaved[2 * i] = softClip(outLeft[i + skip]);
                    interleaved[2 * i + 1] = softClip(outRight[i + skip]);
                }
                if (keep) {
                    std::copy_n(interleaved.data(), keep * 2, output);
                    return static_cast<int>(keep);
                }
                continue;
            }
            if (available < 0) {
                finished = true;
                return -1;
            }
            if (finalSent)
                throw std::runtime_error("DSP stalled before reporting completion");
            size_t count;
            if (pad) {
                count = std::min(BLOCK, pad);
                pad -= count;
                std::fill_n(left.data(), count, 0);
                std::fill_n(right.data(), count, 0);
            } else {
                auto decodeBegin = std::chrono::steady_clock::now();
                count = static_cast<size_t>(
                        std::min<uint64_t>(BLOCK, sourceEnd - sourceCursor));
                count = static_cast<size_t>(readFrames(input.data(), count));
                if (count == 0 && sourceCursor != sourceEnd)
                    throw std::runtime_error(
                            "Audio ended before requested source range");
                mixAccompaniment(count);
                sourceCursor += count;
                for (size_t i = 0; i < count; ++i) {
                    left[i] = softClip(0.85f * input[i * sourceChannels]);
                    right[i] = sourceChannels == 1
                            ? left[i]
                            : softClip(0.85f * input[i * sourceChannels + 1]);
                }
                decodeNanos += std::chrono::duration_cast<std::chrono::nanoseconds>(
                        std::chrono::steady_clock::now() - decodeBegin).count();
            }
            const float* ptrs[] = {left.data(), right.data()};
            finalSent = pad == 0 && sourceCursor == sourceEnd;
            auto processBegin = std::chrono::steady_clock::now();
            dsp->process(ptrs, count, finalSent);
            uint64_t elapsed = std::chrono::duration_cast<std::chrono::nanoseconds>(
                    std::chrono::steady_clock::now() - processBegin).count();
            processNanos += elapsed;
            maxProcessNanos = std::max(maxProcessNanos, elapsed);
            inputFrames += count;
        }
    }
};

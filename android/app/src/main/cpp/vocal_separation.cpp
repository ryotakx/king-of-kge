#include "vocal_separation.h"

#include <algorithm>
#include <cmath>
#include <stdexcept>
#include <utility>

static constexpr double Pi = 3.14159265358979323846;

static double sinc(double x) {
    return x == 0 ? 1.0 : std::sin(Pi * x) / (Pi * x);
}

static inline float demucsSoftClip(float x) {
    const float ax = std::fabs(x);
    if (ax <= 0.95f) return x;
    const float shaped = 0.95f + 0.05f * std::tanh((ax - 0.95f) / 0.05f);
    return x < 0.0f ? -shaped : shaped;
}

VocalSeparation::Resampler::Resampler(double cutoff) {
    for (int phase = 0; phase < Phases; ++phase) {
        auto& weights = coefficients[phase];
        const double fraction = phase / static_cast<double>(Phases);
        double sum = 0;
        for (int tap = 0; tap < 2 * Radius; ++tap) {
            double distance = tap - Radius + 1 - fraction;
            weights[tap] = static_cast<float>(cutoff * sinc(distance * cutoff) *
                                              sinc(distance / Radius));
            sum += weights[tap];
        }
        for (float& weight : weights) weight = static_cast<float>(weight / sum);
    }
}

float VocalSeparation::Resampler::at(const std::vector<float>& samples, int channels,
                                    int channel, double index) const {
    const int center = static_cast<int>(std::floor(index));
    const int phase = std::clamp(static_cast<int>((index - center) * Phases), 0, Phases - 1);
    const auto& weights = coefficients[phase];
    const int frames = static_cast<int>(samples.size() / channels);
    const int start = center - Radius + 1;
    float value = 0;
    for (int tap = std::max(0, -start); tap < std::min(2 * Radius, frames - start); ++tap) {
        value += weights[tap] * samples[(start + tap) * channels + channel];
    }
    return value;
}

VocalSeparation::VocalSeparation(int rate, int channelCount, uint64_t frames, Read read,
                                 int segmentSampleCount)
    : sampleRate(rate), channels(channelCount), sourceFrames(frames), readSource(std::move(read)),
      segmentSamples(segmentSampleCount),
      toModel(std::min(1.0, ModelRate / static_cast<double>(rate))),
      fromModel(std::min(1.0, rate / static_cast<double>(ModelRate))) {
    if (segmentSamples < 4096) {
        throw std::invalid_argument("Unsupported separation segment length");
    }
}

int VocalSeparation::maxOutputFrames() const {
    const int stride = segmentSamples - segmentSamples / 4;
    return static_cast<int>((static_cast<int64_t>(stride) * sampleRate + ModelRate - 1) / ModelRate);
}

int VocalSeparation::maxDemucsOutputFrames() const {
    return maxOutputFrames();
}

bool VocalSeparation::prepareSegment(float* tensor) {
    if (outputFrame == sourceFrames) return false;
    const double ratio = sampleRate / static_cast<double>(ModelRate);
    readStart = std::max<int64_t>(0, std::floor(targetFrame * ratio) - Resampler::Radius);
    const uint64_t readEnd = std::min<uint64_t>(sourceFrames,
            std::ceil((targetFrame + segmentSamples) * ratio) + Resampler::Radius);
    const uint64_t frames = readEnd - readStart;
    source.resize(frames * channels);
    if (!readSource(readStart, frames, source.data()))
        throw std::runtime_error("Cannot decode original for separation");
    for (int i = 0; i < segmentSamples; ++i) {
        const double position = (targetFrame + i) * ratio;
        for (int channel = 0; channel < 2; ++channel) {
            const int sourceChannel = std::min(channel, channels - 1);
            const double index = position - readStart;
            if (position >= sourceFrames) tensor[channel * segmentSamples + i] = 0;
            else if (sampleRate == ModelRate) tensor[channel * segmentSamples + i] =
                    source[static_cast<uint64_t>(index) * channels + sourceChannel];
            else tensor[channel * segmentSamples + i] = toModel.at(source, channels, sourceChannel, index);
        }
    }
    return true;
}

bool VocalSeparation::prepareDemucs(float* tensor) {
    return prepareSegment(tensor);
}

int VocalSeparation::renderInstrumental(const float* stereoPlanar, int16_t* pcm) {
    const int overlap = segmentSamples / 4;
    const int stride = segmentSamples - overlap;
    constexpr int padding = Resampler::Radius;
    demucsWaveform.resize(2 * (segmentSamples + padding));
    std::copy(demucsHistory.begin(), demucsHistory.end(), demucsWaveform.begin());
    if (demucsTail.empty()) demucsTail.resize(2 * overlap);
    for (int i = 0; i < segmentSamples; ++i) {
        for (int channel = 0; channel < 2; ++channel) {
            float value = stereoPlanar[channel * segmentSamples + i];
            if (!std::isfinite(value)) throw std::runtime_error("Invalid separation output");
            if (targetFrame != 0 && i < overlap) {
                const float blend = static_cast<float>(i) / overlap;
                value = demucsTail[2 * i + channel] * (1 - blend) + value * blend;
            }
            demucsWaveform[2 * (i + padding) + channel] = value;
        }
    }
    std::copy_n(demucsWaveform.begin() + 2 * (stride + padding), 2 * overlap, demucsTail.begin());
    std::copy_n(demucsWaveform.begin() + 2 * stride, 2 * padding, demucsHistory.begin());
    const uint64_t end = std::min<uint64_t>(sourceFrames,
            ((targetFrame + stride) * sampleRate + ModelRate - 1) / ModelRate);
    const int frames = static_cast<int>(end - outputFrame);
    for (int i = 0; i < frames; ++i) {
        const double index = (outputFrame + i) * (ModelRate / static_cast<double>(sampleRate)) - targetFrame;
        if (channels == 1) {
            float l, r;
            if (sampleRate == ModelRate) {
                const int offset = 2 * (static_cast<int>(index) + padding);
                l = demucsWaveform[offset];
                r = demucsWaveform[offset + 1];
            } else {
                l = fromModel.at(demucsWaveform, 2, 0, index + padding);
                r = fromModel.at(demucsWaveform, 2, 1, index + padding);
            }
            const float mono = demucsSoftClip(0.5f * (l + r));
            pcm[i] = static_cast<int16_t>(
                    std::lround(std::clamp(mono * 32768.0f, -32768.0f, 32767.0f)));
        } else {
            for (int channel = 0; channel < channels; ++channel) {
                const float raw = sampleRate == ModelRate
                        ? demucsWaveform[2 * (static_cast<int>(index) + padding) + channel]
                        : fromModel.at(demucsWaveform, 2, channel, index + padding);
                const float value = demucsSoftClip(raw);
                pcm[i * channels + channel] = static_cast<int16_t>(
                        std::lround(std::clamp(value * 32768.0f, -32768.0f, 32767.0f)));
            }
        }
    }
    outputFrame = end;
    targetFrame += stride;
    return frames;
}

int VocalSeparation::renderDemucs(const float* tensor, int16_t* pcm) {
    instrumentalScratch.resize(static_cast<size_t>(2) * segmentSamples);
    for (int channel = 0; channel < 2; ++channel) {
        for (int i = 0; i < segmentSamples; ++i) {
            float value = 0;
            for (int stem = 0; stem < 3; ++stem) {
                value += tensor[(stem * 2 + channel) * segmentSamples + i];
            }
            instrumentalScratch[channel * segmentSamples + i] = value;
        }
    }
    return renderInstrumental(instrumentalScratch.data(), pcm);
}

#include "vocal_separation.h"

#include <algorithm>
#include <cmath>
#include <stdexcept>
#include <utility>

static constexpr double Pi = 3.14159265358979323846;

static double sinc(double x) {
    return x == 0 ? 1.0 : std::sin(Pi * x) / (Pi * x);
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

VocalSeparation::VocalSeparation(int rate, int channelCount, uint64_t frames, Read read)
    : sampleRate(rate), channels(channelCount), sourceFrames(frames), readSource(std::move(read)),
      toModel(std::min(1.0, ModelRate / static_cast<double>(rate))),
      fromModel(std::min(1.0, rate / static_cast<double>(ModelRate))),
      forward(kiss_fftr_alloc(FftSize, 0, nullptr, nullptr), std::free),
      inverse(kiss_fftr_alloc(FftSize, 1, nullptr, nullptr), std::free),
      normalizer(WindowSamples, 0), waveform(2 * WindowSamples), previousTail(2 * Overlap) {
    if (!forward || !inverse) throw std::runtime_error("Cannot allocate separation FFT");
    for (int i = 0; i < FftSize; ++i) {
        window[i] = static_cast<float>(0.5 - 0.5 * std::cos(2 * Pi * i / FftSize));
    }
    for (int frame = 0; frame < TimeBins; ++frame) {
        const int start = frame * Hop - Context;
        for (int i = std::max(0, -start); i < std::min(FftSize, WindowSamples - start); ++i)
            normalizer[start + i] += window[i] * window[i];
    }
}

int VocalSeparation::maxOutputFrames() const {
    return static_cast<int>((static_cast<int64_t>(Step) * sampleRate + ModelRate - 1) /
                            ModelRate);
}

int VocalSeparation::maxDemucsOutputFrames() const {
    constexpr int stride = DemucsSamples - DemucsSamples / 4;
    return static_cast<int>((static_cast<int64_t>(stride) * sampleRate + ModelRate - 1) / ModelRate);
}

bool VocalSeparation::prepareDemucs(float* tensor) {
    if (outputFrame == sourceFrames) return false;
    const double ratio = sampleRate / static_cast<double>(ModelRate);
    readStart = std::max<int64_t>(0, std::floor(targetFrame * ratio) - Resampler::Radius);
    const uint64_t readEnd = std::min<uint64_t>(sourceFrames,
            std::ceil((targetFrame + DemucsSamples) * ratio) + Resampler::Radius);
    const uint64_t frames = readEnd - readStart;
    source.resize(frames * channels);
    if (!readSource(readStart, frames, source.data()))
        throw std::runtime_error("Cannot decode original for Demucs");
    for (int i = 0; i < DemucsSamples; ++i) {
        const double position = (targetFrame + i) * ratio;
        for (int channel = 0; channel < 2; ++channel) {
            const int sourceChannel = std::min(channel, channels - 1);
            const double index = position - readStart;
            if (position >= sourceFrames) tensor[channel * DemucsSamples + i] = 0;
            else if (sampleRate == ModelRate) tensor[channel * DemucsSamples + i] =
                    source[static_cast<uint64_t>(index) * channels + sourceChannel];
            else tensor[channel * DemucsSamples + i] = toModel.at(source, channels, sourceChannel, index);
        }
    }
    return true;
}

int VocalSeparation::renderDemucs(const float* tensor, int16_t* pcm) {
    constexpr int overlap = DemucsSamples / 4;
    constexpr int stride = DemucsSamples - overlap;
    constexpr int padding = Resampler::Radius;
    demucsWaveform.resize(2 * (DemucsSamples + padding));
    std::copy(demucsHistory.begin(), demucsHistory.end(), demucsWaveform.begin());
    if (demucsTail.empty()) demucsTail.resize(2 * overlap);
    for (int i = 0; i < DemucsSamples; ++i) {
        for (int channel = 0; channel < 2; ++channel) {
            float value = 0;
            for (int stem = 0; stem < 3; ++stem)
                value += tensor[(stem * 2 + channel) * DemucsSamples + i];
            if (!std::isfinite(value)) throw std::runtime_error("Invalid Demucs output");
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
        for (int channel = 0; channel < channels; ++channel) {
            const float value = sampleRate == ModelRate
                    ? demucsWaveform[2 * (static_cast<int>(index) + padding) + channel]
                    : fromModel.at(demucsWaveform, 2, channel, index + padding);
            pcm[i * channels + channel] = static_cast<int16_t>(
                    std::lround(std::clamp(value * 0.68f * 32768.0f, -32768.0f, 32767.0f)));
        }
    }
    outputFrame = end;
    targetFrame += stride;
    return frames;
}

bool VocalSeparation::prepare(float* tensor) {
    if (outputFrame == sourceFrames) return false;
    const double ratio = sampleRate / static_cast<double>(ModelRate);
    const int64_t windowStart = targetFrame - Context;
    readStart = std::max<int64_t>(0, std::floor(windowStart * ratio) - Resampler::Radius);
    const uint64_t readEnd = std::min<uint64_t>(sourceFrames,
            std::ceil((windowStart + WindowSamples) * ratio) + Resampler::Radius);
    const uint64_t frames = readEnd - readStart;
    source.resize(frames * channels);
    if (!readSource(readStart, frames, source.data()))
        throw std::runtime_error("Cannot decode original for separation");

    for (int i = 0; i < WindowSamples; ++i) {
        const double index = (windowStart + i) * ratio - readStart;
        for (int channel = 0; channel < 2; ++channel) {
            const int sourceChannel = std::min(channel, channels - 1);
            if (sampleRate == ModelRate) {
                const int frame = static_cast<int>(index);
                waveform[2 * i + channel] = frame >= 0 && frame < static_cast<int>(frames)
                        ? source[frame * channels + sourceChannel] : 0.0f;
            } else {
                waveform[2 * i + channel] = toModel.at(source, channels, sourceChannel, index);
            }
        }
    }

    for (int channel = 0; channel < 2; ++channel) {
        float* real = tensor + 2 * channel * FrequencyBins * TimeBins;
        float* imaginary = real + FrequencyBins * TimeBins;
        for (int frame = 0; frame < TimeBins; ++frame) {
            const int start = frame * Hop - Context;
            for (int i = 0; i < FftSize; ++i) {
                int index = std::abs(start + i);
                if (index >= WindowSamples) index = 2 * WindowSamples - 2 - index;
                time[i] = waveform[2 * index + channel] * window[i];
            }
            kiss_fftr(forward.get(), time.data(), spectrum.data());
            for (int bin = 0; bin < FrequencyBins; ++bin) {
                real[bin * TimeBins + frame] = spectrum[bin].r;
                imaginary[bin * TimeBins + frame] = spectrum[bin].i;
            }
        }
    }
    return true;
}

int VocalSeparation::render(const float* tensor, int16_t* pcm) {
    std::fill(waveform.begin(), waveform.end(), 0);
    std::fill(spectrum.begin() + FrequencyBins, spectrum.end(), kiss_fft_cpx{0, 0});
    for (int channel = 0; channel < 2; ++channel) {
        const float* real = tensor + 2 * channel * FrequencyBins * TimeBins;
        const float* imaginary = real + FrequencyBins * TimeBins;
        for (int frame = 0; frame < TimeBins; ++frame) {
            for (int bin = 0; bin < FrequencyBins; ++bin) {
                spectrum[bin] = {real[bin * TimeBins + frame], imaginary[bin * TimeBins + frame]};
            }
            kiss_fftri(inverse.get(), spectrum.data(), time.data());
            const int start = frame * Hop - Context;
            for (int i = std::max(0, -start); i < std::min(FftSize, WindowSamples - start); ++i) {
                waveform[2 * (start + i) + channel] += time[i] * window[i] / FftSize;
            }
        }
    }
    for (int i = 0; i < WindowSamples; ++i) {
        waveform[2 * i] /= normalizer[i];
        waveform[2 * i + 1] /= normalizer[i];
    }
    if (targetFrame != 0) {
        for (int i = 0; i < Overlap; ++i) {
            const float mix = static_cast<float>(i) / Overlap;
            for (int channel = 0; channel < 2; ++channel) {
                float& current = waveform[2 * (Context + i) + channel];
                const float previous = previousTail[2 * i + channel];
                current = previous + mix * (current - previous);
            }
        }
    }
    std::copy_n(waveform.begin() + 2 * (Context + Step), 2 * Overlap, previousTail.begin());

    const uint64_t end = std::min<uint64_t>(sourceFrames,
             ((targetFrame + Step) * sampleRate + ModelRate - 1) / ModelRate);
    const int frames = static_cast<int>(end - outputFrame);
    for (int i = 0; i < frames; ++i) {
        const uint64_t sourceIndex = outputFrame + i;
        const double vocalIndex = sourceIndex * (ModelRate / static_cast<double>(sampleRate)) -
                                  targetFrame + Context;
        for (int channel = 0; channel < channels; ++channel) {
            float vocal = sampleRate == ModelRate
                    ? waveform[2 * static_cast<int>(vocalIndex) + channel]
                    : fromModel.at(waveform, 2, channel, vocalIndex);
            float accompaniment = source[(sourceIndex - readStart) * channels + channel] - vocal;
            if (!std::isfinite(accompaniment)) throw std::runtime_error("Invalid separation output");
            pcm[i * channels + channel] = static_cast<int16_t>(
                    std::lround(std::clamp(accompaniment * 32768.0f, -32768.0f, 32767.0f)));
        }
    }
    outputFrame = end;
    targetFrame += Step;
    return frames;
}

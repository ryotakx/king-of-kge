#pragma once

#include <array>
#include <cstdint>
#include <cstdlib>
#include <functional>
#include <memory>
#include <vector>
#include <kiss_fftr.h>

class VocalSeparation {
public:
    static constexpr int ModelRate = 44100;
    static constexpr int TimeBins = 256;
    static constexpr int FrequencyBins = 2048;
    static constexpr int TensorSamples = 4 * TimeBins * FrequencyBins;

    using Read = std::function<bool(uint64_t, uint64_t, float*)>;

    VocalSeparation(int sampleRate, int channels, uint64_t frames, Read read);
    bool prepare(float* tensor);
    int render(const float* tensor, int16_t* pcm);
    int maxOutputFrames() const;
    bool prepareDemucs(float* tensor);
    int renderDemucs(const float* tensor, int16_t* pcm);
    int maxDemucsOutputFrames() const;
    static constexpr int DemucsSamples = 343980;

private:
    static constexpr int FftSize = 6144;
    static constexpr int Hop = 1024;
    static constexpr int Context = FftSize / 2;
    static constexpr int WindowSamples = (TimeBins - 1) * Hop;
    static constexpr int Overlap = 12288;
    static constexpr int Step = WindowSamples - 2 * Context - Overlap;

    class Resampler {
    public:
        static constexpr int Radius = 8;
        explicit Resampler(double cutoff);
        float at(const std::vector<float>& samples, int channels, int channel, double index) const;
    private:
        static constexpr int Phases = 256;
        std::array<std::array<float, 2 * Radius>, Phases> coefficients;
    };

    int sampleRate;
    int channels;
    uint64_t sourceFrames;
    Read readSource;
    Resampler toModel;
    Resampler fromModel;
    using RealFft = std::unique_ptr<kiss_fftr_state, decltype(&std::free)>;
    RealFft forward;
    RealFft inverse;
    std::array<float, FftSize> window;
    std::array<float, FftSize> time;
    std::array<kiss_fft_cpx, FftSize / 2 + 1> spectrum;
    std::vector<float> normalizer;
    std::vector<float> source;
    std::vector<float> waveform;
    std::vector<float> previousTail;
    std::vector<float> demucsWaveform;
    std::vector<float> demucsTail;
    std::array<float, 2 * Resampler::Radius> demucsHistory = {};
    int64_t targetFrame = 0;
    uint64_t outputFrame = 0;
    uint64_t readStart = 0;
};

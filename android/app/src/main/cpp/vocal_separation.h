#pragma once

#include <array>
#include <cstdint>
#include <functional>
#include <vector>

class VocalSeparation {
public:
    static constexpr int ModelRate = 44100;
    static constexpr int DemucsSamples = 343980;

    using Read = std::function<bool(uint64_t, uint64_t, float*)>;

    VocalSeparation(int sampleRate, int channels, uint64_t frames, Read read,
                    int segmentSamples = DemucsSamples);
    bool prepareSegment(float* tensor);
    int renderInstrumental(const float* stereoPlanar, int16_t* pcm);
    int maxOutputFrames() const;
    int segmentSampleCount() const { return segmentSamples; }

    bool prepareDemucs(float* tensor);
    int renderDemucs(const float* tensor, int16_t* pcm);
    int maxDemucsOutputFrames() const;

private:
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
    int segmentSamples;
    Resampler toModel;
    Resampler fromModel;
    std::vector<float> source;
    std::vector<float> demucsWaveform;
    std::vector<float> demucsTail;
    std::vector<float> instrumentalScratch;
    std::array<float, 2 * Resampler::Radius> demucsHistory = {};
    int64_t targetFrame = 0;
    uint64_t outputFrame = 0;
    uint64_t readStart = 0;
};

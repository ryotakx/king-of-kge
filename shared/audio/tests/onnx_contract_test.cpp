#include "onnx_model_contract.hpp"
#include "vocal_separation.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <iostream>
#include <vector>

namespace {

void testCanonicalModelIdAndDefaults() {
    assert(canonicalModelId(nullptr) == "ht-demucs");
    assert(canonicalModelId("") == "ht-demucs");
    assert(canonicalModelId("htdemucs") == "ht-demucs");
    assert(canonicalModelId("htdemucs-v2") == "ht-demucs");
    assert(canonicalModelId("HT-Demucs") == "ht-demucs");
    assert(canonicalModelId("kim") == "mel-band-roformer-kim");
    assert(canonicalModelId("Mel-Band-RoFormer-Kim") == "mel-band-roformer-kim");

    assert(defaultSegmentSamplesForModel("ht-demucs") == 343980);
    assert(defaultSegmentSamplesForModel("mel-band-roformer-kim") == 352800);
}

void testSeparationPlanResolution() {
    // 1. Standard HT-Demucs 4-stem signature: mix [1,2,343980] -> stems [1,4,2,343980]
    {
        OnnxTensorSpec input{"mix", {1, 2, 343980}};
        std::vector<OnnxTensorSpec> outputs{{"stems", {1, 4, 2, 343980}}};
        OnnxSeparationPlan plan = resolveOnnxSeparationPlan(input, outputs, "ht-demucs");
        assert(plan.inputName == "mix");
        assert(plan.outputName == "stems");
        assert(plan.outputIndex == 0);
        assert(plan.segmentSamples == 343980);
        assert(plan.outputMode == OnnxOutputMode::FourStemSumFirstThree);
        assert(requiredOutputFloats(plan.outputMode, plan.segmentSamples) == 4U * 2U * 343980U);
    }

    // 2. Unified Kim with vocals + instrumental outputs: prefers instrumental
    {
        OnnxTensorSpec input{"audio", {-1, 2, 352800}};
        std::vector<OnnxTensorSpec> outputs{
            {"vocals", {1, 2, 352800}},
            {"instrumental", {1, 2, 352800}}
        };
        OnnxSeparationPlan plan = resolveOnnxSeparationPlan(input, outputs, "kim");
        assert(plan.inputName == "audio");
        assert(plan.outputName == "instrumental");
        assert(plan.outputIndex == 1);
        assert(plan.segmentSamples == 352800);
        assert(plan.outputMode == OnnxOutputMode::DirectStereoInstrumental);
    }

    // 3. Kim single vocal output with dynamic axis -> VocalsSubtract
    {
        OnnxTensorSpec input{"mix", {1, 2, -1}};
        std::vector<OnnxTensorSpec> outputs{{"vocals", {1, 2, -1}}};
        OnnxSeparationPlan plan = resolveOnnxSeparationPlan(input, outputs, "mel-band-roformer-kim");
        assert(plan.segmentSamples == 352800);
        assert(plan.outputMode == OnnxOutputMode::DirectStereoVocalsSubtract);
    }

    // 4. Unified 2-stem output [1, 2, 2, N] -> TwoStemFirstInstrumental
    {
        OnnxTensorSpec input{"mix", {1, 2, 16384}};
        std::vector<OnnxTensorSpec> outputs{{"stems", {1, 2, 2, 16384}}};
        OnnxSeparationPlan plan = resolveOnnxSeparationPlan(input, outputs, "mel-band-roformer-kim");
        assert(plan.segmentSamples == 16384);
        assert(plan.outputMode == OnnxOutputMode::TwoStemFirstInstrumental);
        assert(requiredOutputFloats(plan.outputMode, plan.segmentSamples) == 2U * 2U * 16384U);
    }

    // 5. Invalid channel count or stem count throws
    bool threw = false;
    try {
        OnnxTensorSpec badInput{"mix", {1, 1, 343980}};
        std::vector<OnnxTensorSpec> outputs{{"stems", {1, 4, 2, 343980}}};
        resolveOnnxSeparationPlan(badInput, outputs, "ht-demucs");
    } catch (const std::runtime_error&) {
        threw = true;
    }
    assert(threw);
}

void testExtractInstrumentalModes() {
    constexpr int N = 4;
    std::vector<float> input(2 * N, 0.0f);
    for (int i = 0; i < N; ++i) {
        input[i] = 0.8f;      // L
        input[N + i] = -0.6f; // R
    }
    std::vector<float> out(2 * N, 0.0f);

    // 4-stem: sum stems 0 + 1 + 2, ignore stem 3 (vocals)
    std::vector<float> fourStem(4 * 2 * N, 0.0f);
    for (int i = 0; i < N; ++i) {
        fourStem[(0 * 2 + 0) * N + i] = 0.1f;
        fourStem[(1 * 2 + 0) * N + i] = 0.2f;
        fourStem[(2 * 2 + 0) * N + i] = 0.3f;
        fourStem[(3 * 2 + 0) * N + i] = 0.9f; // vocal stem ignored
        fourStem[(0 * 2 + 1) * N + i] = -0.1f;
        fourStem[(1 * 2 + 1) * N + i] = -0.1f;
        fourStem[(2 * 2 + 1) * N + i] = -0.2f;
        fourStem[(3 * 2 + 1) * N + i] = -0.9f;
    }
    extractInstrumentalPlanar(OnnxOutputMode::FourStemSumFirstThree,
                              input.data(), fourStem.data(), N, out.data());
    for (int i = 0; i < N; ++i) {
        assert(std::fabs(out[i] - 0.6f) < 1e-5f);
        assert(std::fabs(out[N + i] + 0.4f) < 1e-5f);
    }

    // VocalsSubtract: instrumental = mix - vocal
    std::vector<float> vocalOnly(2 * N, 0.0f);
    for (int i = 0; i < N; ++i) {
        vocalOnly[i] = 0.3f;
        vocalOnly[N + i] = -0.1f;
    }
    extractInstrumentalPlanar(OnnxOutputMode::DirectStereoVocalsSubtract,
                              input.data(), vocalOnly.data(), N, out.data());
    for (int i = 0; i < N; ++i) {
        assert(std::fabs(out[i] - 0.5f) < 1e-5f);
        assert(std::fabs(out[N + i] + 0.5f) < 1e-5f);
    }
}

void testGeneralizedVocalSeparationRoundTrip() {
    constexpr int rate = 44100;
    constexpr int channels = 2;
    constexpr int segSamples = 8192;
    constexpr uint64_t totalFrames = 20000;

    std::vector<float> src(totalFrames * channels);
    for (uint64_t f = 0; f < totalFrames; ++f) {
        const float val = 0.25f * std::sin(2.0f * 3.14159265f * 440.0f * static_cast<float>(f) / rate);
        src[f * 2 + 0] = val;
        src[f * 2 + 1] = -val;
    }

    VocalSeparation sep(rate, channels, totalFrames,
            [&](uint64_t start, uint64_t count, float* dst) -> bool {
                std::copy_n(src.data() + start * channels, count * channels, dst);
                return true;
            },
            segSamples);

    assert(sep.segmentSampleCount() == segSamples);
    std::vector<float> inputTensor(2U * segSamples);
    std::vector<int16_t> outPcm(sep.maxOutputFrames() * channels);
    uint64_t totalOut = 0;

    while (sep.prepareSegment(inputTensor.data())) {
        // Treat identity instrumental == inputTensor (pure backing round-trip)
        const int rendered = sep.renderInstrumental(inputTensor.data(), outPcm.data());
        assert(rendered > 0);
        totalOut += static_cast<uint64_t>(rendered);
    }
    assert(totalOut == totalFrames);
}

} // namespace

int main() {
    testCanonicalModelIdAndDefaults();
    testSeparationPlanResolution();
    testExtractInstrumentalModes();
    testGeneralizedVocalSeparationRoundTrip();
    std::cout << "ALL C++ ONNX CONTRACT & VOCAL SEPARATION TESTS PASSED\n";
    return 0;
}

#pragma once

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <vector>

struct OnnxTensorSpec {
    std::string name;
    std::vector<int64_t> dims;
};

enum class OnnxOutputMode {
    FourStemSumFirstThree,
    TwoStemFirstInstrumental,
    DirectStereoInstrumental,
    DirectStereoVocalsSubtract
};

struct OnnxSeparationPlan {
    std::string inputName;
    std::string outputName;
    size_t outputIndex = 0;
    int segmentSamples = 343980;
    OnnxOutputMode outputMode = OnnxOutputMode::FourStemSumFirstThree;
};

namespace detail {
inline std::string lowerAscii(const char* raw) {
    if (!raw) return {};
    std::string out(raw);
    for (char& ch : out) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return out;
}

inline bool containsToken(const std::string& haystack, const char* needle) {
    return haystack.find(needle) != std::string::npos;
}

inline bool isDimOneOrDynamic(int64_t dim) {
    return dim == 1 || dim <= 0;
}

inline bool isDimExactOrDynamic(int64_t dim, int64_t expected) {
    return dim == expected || dim <= 0;
}

inline int scoreOutputCandidate(const OnnxTensorSpec& spec) {
    const std::string name = lowerAscii(spec.name.c_str());
    if (containsToken(name, "instrumental") || containsToken(name, "accompaniment") ||
        containsToken(name, "accomp") || containsToken(name, "backing") ||
        containsToken(name, "no_vocal") || containsToken(name, "novocal") ||
        containsToken(name, "no-vocal") || containsToken(name, "stems")) {
        return 10;
    }
    if (spec.dims.size() == 4) return 5;
    if (spec.dims.size() == 3) return 4;
    return 0;
}
} // namespace detail

inline std::string canonicalModelId(const char* raw) {
    const std::string lower = detail::lowerAscii(raw);
    if (lower.empty() || lower == "ht-demucs" || lower == "htdemucs" ||
        lower == "htdemucs-v1" || lower == "htdemucs-v2" || lower == "ht" ||
        detail::containsToken(lower, "demucs")) {
        return "ht-demucs";
    }
    if (lower == "mel-band-roformer-kim" || lower == "kim" ||
        detail::containsToken(lower, "roformer")) {
        return "mel-band-roformer-kim";
    }
    return lower;
}

inline int defaultSegmentSamplesForModel(const std::string& modelId) {
    if (modelId == "mel-band-roformer-kim") {
        return 352800; // 8.0s @ 44100 Hz
    }
    return 343980; // 7.8s @ 44100 Hz (HT-Demucs)
}

inline OnnxOutputMode resolveOutputModeForLayout(const std::vector<int64_t>& dims,
                                                 const std::string& outputName,
                                                 int segmentSamples) {
    if (dims.size() == 4) {
        if (!detail::isDimOneOrDynamic(dims[0]) ||
            !detail::isDimExactOrDynamic(dims[2], 2) ||
            !detail::isDimExactOrDynamic(dims[3], segmentSamples)) {
            throw std::runtime_error("Unsupported 4D ONNX separation output tensor shape");
        }
        if (dims[1] == 4) return OnnxOutputMode::FourStemSumFirstThree;
        if (dims[1] == 2) return OnnxOutputMode::TwoStemFirstInstrumental;
        throw std::runtime_error("Unsupported 4D stem count in ONNX output");
    }
    if (dims.size() == 3) {
        if (!detail::isDimOneOrDynamic(dims[0]) ||
            !detail::isDimExactOrDynamic(dims[1], 2) ||
            !detail::isDimExactOrDynamic(dims[2], segmentSamples)) {
            throw std::runtime_error("Unsupported 3D ONNX separation output tensor shape");
        }
        const std::string lower = detail::lowerAscii(outputName.c_str());
        const bool explicitInstrumental =
                detail::containsToken(lower, "no_vocal") ||
                detail::containsToken(lower, "no-vocal") ||
                detail::containsToken(lower, "novocal") ||
                detail::containsToken(lower, "instrumental") ||
                detail::containsToken(lower, "accompaniment") ||
                detail::containsToken(lower, "accomp") ||
                detail::containsToken(lower, "backing");
        if (!explicitInstrumental && detail::containsToken(lower, "vocal")) {
            return OnnxOutputMode::DirectStereoVocalsSubtract;
        }
        return OnnxOutputMode::DirectStereoInstrumental;
    }
    throw std::runtime_error("Unsupported ONNX separation tensor layout");
}

inline OnnxSeparationPlan resolveOnnxSeparationPlan(
        const OnnxTensorSpec& input,
        const std::vector<OnnxTensorSpec>& outputs,
        const char* modelIdHint) {
    if (input.name.empty()) {
        throw std::runtime_error("Missing ONNX separation input name");
    }
    if (input.dims.size() != 3 ||
        !detail::isDimOneOrDynamic(input.dims[0]) ||
        !detail::isDimExactOrDynamic(input.dims[1], 2)) {
        throw std::runtime_error("Unsupported ONNX separation input tensor shape");
    }
    if (outputs.empty()) {
        throw std::runtime_error("ONNX separation model has no output tensors");
    }

    int segmentSamples = defaultSegmentSamplesForModel(canonicalModelId(modelIdHint));
    if (input.dims[2] > 0) {
        if (input.dims[2] < 4096 || input.dims[2] > 44100 * 30) {
            throw std::runtime_error("Unsupported ONNX separation segment sample length");
        }
        segmentSamples = static_cast<int>(input.dims[2]);
    }

    size_t bestIndex = 0;
    int bestScore = detail::scoreOutputCandidate(outputs[0]);
    for (size_t i = 1; i < outputs.size(); ++i) {
        const int score = detail::scoreOutputCandidate(outputs[i]);
        if (score > bestScore) {
            bestScore = score;
            bestIndex = i;
        }
    }

    const OnnxTensorSpec& chosen = outputs[bestIndex];
    if (chosen.name.empty()) {
        throw std::runtime_error("Missing ONNX separation output name");
    }

    OnnxSeparationPlan plan;
    plan.inputName = input.name;
    plan.outputName = chosen.name;
    plan.outputIndex = bestIndex;
    plan.segmentSamples = segmentSamples;
    plan.outputMode = resolveOutputModeForLayout(chosen.dims, chosen.name, segmentSamples);
    return plan;
}

inline size_t requiredOutputFloats(OnnxOutputMode mode, int segmentSamples) {
    const size_t n = static_cast<size_t>(segmentSamples);
    switch (mode) {
        case OnnxOutputMode::FourStemSumFirstThree:
            return 4U * 2U * n;
        case OnnxOutputMode::TwoStemFirstInstrumental:
            return 2U * 2U * n;
        case OnnxOutputMode::DirectStereoInstrumental:
        case OnnxOutputMode::DirectStereoVocalsSubtract:
            return 2U * n;
    }
    throw std::runtime_error("Unknown ONNX output mode");
}

inline void extractInstrumentalPlanar(OnnxOutputMode mode,
                                      const float* inputPlanar,
                                      const float* outputData,
                                      int segmentSamples,
                                      float* outStereoPlanar) {
    if (!outputData || !outStereoPlanar || segmentSamples <= 0) {
        throw std::runtime_error("Invalid separation buffer pointers");
    }
    if (mode == OnnxOutputMode::DirectStereoVocalsSubtract && !inputPlanar) {
        throw std::runtime_error("Missing input planar buffer for vocal subtraction");
    }
    const size_t n = static_cast<size_t>(segmentSamples);
    for (size_t ch = 0; ch < 2; ++ch) {
        for (size_t i = 0; i < n; ++i) {
            float value = 0.0f;
            switch (mode) {
                case OnnxOutputMode::FourStemSumFirstThree:
                    value = outputData[(0U * 2U + ch) * n + i] +
                            outputData[(1U * 2U + ch) * n + i] +
                            outputData[(2U * 2U + ch) * n + i];
                    break;
                case OnnxOutputMode::TwoStemFirstInstrumental:
                case OnnxOutputMode::DirectStereoInstrumental:
                    value = outputData[ch * n + i];
                    break;
                case OnnxOutputMode::DirectStereoVocalsSubtract:
                    value = inputPlanar[ch * n + i] - outputData[ch * n + i];
                    break;
            }
            if (!std::isfinite(value)) {
                throw std::runtime_error("Invalid separation output");
            }
            outStereoPlanar[ch * n + i] = value;
        }
    }
}

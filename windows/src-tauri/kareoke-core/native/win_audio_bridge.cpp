#include "win_audio_bridge.h"

#define DR_FLAC_IMPLEMENTATION
#include "engine.hpp"
#include "onnx_model_contract.hpp"
#include "vocal_separation.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

#ifdef KAREOKE_HAS_ONNXRUNTIME_C_API
#include <onnxruntime_c_api.h>
#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <dlfcn.h>
#endif
#endif

struct KWinAudioEngine {
    explicit KWinAudioEngine(const char* path) : engine(path) {}
    Engine engine;
};

struct KWinAudioRing {
    static constexpr uint64_t capacity = BLOCK * 8;
    std::array<float, capacity * 2> samples{};
    std::atomic<uint64_t> produced{0};
    std::atomic<uint64_t> consumed{0};
};

static_assert(std::atomic<uint64_t>::is_always_lock_free);

KWinAudioEngine* kWinAudioOpen(const char* path, KWinAudioInfo* info) {
    if (!path || !info) return nullptr;
    try {
        auto audio = std::make_unique<KWinAudioEngine>(path);
        const auto& engine = audio->engine;
        *info = {static_cast<uint32_t>(engine.sampleRate),
                 static_cast<uint32_t>(engine.sourceChannels), engine.totalPCMFrames};
        return audio.release();
    } catch (...) {
        return nullptr;
    }
}

void kWinAudioClose(KWinAudioEngine* audio) { delete audio; }

bool kWinAudioValidate(KWinAudioEngine* audio) {
    if (!audio) return false;
    try {
        auto& engine = audio->engine;
        if (!engine.seek(0)) return false;
        std::array<float, BLOCK * 2> samples{};
        engine.sourceCursor = 0;
        while (engine.sourceCursor < engine.totalPCMFrames) {
            auto count = std::min<uint64_t>(BLOCK, engine.totalPCMFrames - engine.sourceCursor);
            if (engine.readFrames(samples.data(), count) != count) return false;
            engine.sourceCursor += count;
        }
        return true;
    } catch (...) {
        return false;
    }
}

bool kWinAudioValidateCompanion(const char* path, KWinAudioInfo info) {
    if (!path || info.channels < 1 || info.channels > 2) return false;
    try {
        AccompanimentSource(path, static_cast<int>(info.sampleRate),
                            static_cast<int>(info.channels), info.frames)
                .validate();
        return true;
    } catch (...) {
        return false;
    }
}

bool kWinAudioAttach(KWinAudioEngine* audio, const char* path) {
    if (!audio || !path) return false;
    try {
        audio->engine.attachAccompaniment(path);
        return true;
    } catch (...) {
        return false;
    }
}

void kWinAudioSetMix(KWinAudioEngine* audio, float mix) {
    if (!audio) return;
    audio->engine.setAccompanimentMix(mix);
}

void kWinAudioSetVocalSolo(KWinAudioEngine* audio, bool enabled) {
    if (!audio) return;
    audio->engine.setVocalSolo(enabled);
}

bool kWinAudioSetPitchAndSpeed(KWinAudioEngine* audio, double pitch, double speed) {
    if (!audio) return false;
    try {
        audio->engine.setPitchAndSpeed(pitch, speed);
        return true;
    } catch (...) {
        return false;
    }
}

bool kWinAudioConfigure(KWinAudioEngine* audio, uint64_t start, uint64_t end,
                        double pitch, double speed) {
    if (!audio) return false;
    try {
        audio->engine.configure(start, end, pitch, speed);
        return true;
    } catch (...) {
        return false;
    }
}

int kWinAudioRender(KWinAudioEngine* audio, float* stereo1024) {
    if (!audio || !stereo1024) return -2;
    try {
        return audio->engine.render(stereo1024);
    } catch (...) {
        return -2;
    }
}

KWinAudioRing* kWinAudioRingOpen(void) { return new (std::nothrow) KWinAudioRing; }

void kWinAudioRingClose(KWinAudioRing* ring) { delete ring; }

void kWinAudioRingReset(KWinAudioRing* ring) {
    if (!ring) return;
    ring->produced.store(0, std::memory_order_relaxed);
    ring->consumed.store(0, std::memory_order_release);
}

int kWinAudioRingFill(KWinAudioRing* ring, KWinAudioEngine* audio) {
    if (!ring || !audio) return -2;
    auto write = ring->produced.load(std::memory_order_relaxed);
    auto read = ring->consumed.load(std::memory_order_acquire);
    std::array<float, BLOCK * 2> block{};
    while (write - read <= KWinAudioRing::capacity - BLOCK) {
        int frames = kWinAudioRender(audio, block.data());
        if (frames < 0) return frames;
        for (int i = 0; i < frames; ++i) {
            auto offset = (write + i) % KWinAudioRing::capacity * 2;
            ring->samples[offset] = block[i * 2];
            ring->samples[offset + 1] = block[i * 2 + 1];
        }
        write += frames;
        ring->produced.store(write, std::memory_order_release);
    }
    return 0;
}

uint64_t kWinAudioRingConsumed(const KWinAudioRing* ring) {
    return ring ? ring->consumed.load(std::memory_order_acquire) : 0;
}

bool kWinAudioRingIsEmpty(const KWinAudioRing* ring) {
    if (!ring) return true;
    return ring->consumed.load(std::memory_order_acquire) ==
           ring->produced.load(std::memory_order_acquire);
}

void kWinAudioRingConsumeInterleaved(KWinAudioRing* ring, float* output, uint32_t frames) {
    if (!output) return;
    if (!ring) {
        std::fill_n(output, static_cast<size_t>(frames) * 2, 0.0f);
        return;
    }
    auto read = ring->consumed.load(std::memory_order_relaxed);
    auto write = ring->produced.load(std::memory_order_acquire);
    auto count = std::min<uint64_t>(frames, write - read);
    for (uint64_t i = 0; i < count; ++i) {
        auto offset = (read + i) % KWinAudioRing::capacity * 2;
        output[i * 2] = ring->samples[offset];
        output[i * 2 + 1] = ring->samples[offset + 1];
    }
    if (count < frames) {
        std::fill(output + count * 2, output + static_cast<size_t>(frames) * 2, 0.0f);
    }
    ring->consumed.store(read + count, std::memory_order_release);
}

#ifdef KAREOKE_HAS_ONNXRUNTIME_C_API
namespace {

const OrtApi* resolveOrtApi(const char* runtime) {
    if (!runtime || !runtime[0]) return nullptr;
    static std::mutex mutex;
    static std::string cachedPath;
    static const OrtApi* cachedApi = nullptr;
    std::lock_guard<std::mutex> lock(mutex);
    if (cachedApi && cachedPath == runtime) return cachedApi;
#ifdef _WIN32
    std::wstring wideRuntime = utf8ToWide(runtime);
    if (wideRuntime.empty()) throw std::runtime_error("Invalid ONNX Runtime library path");
    HMODULE handle = LoadLibraryW(wideRuntime.c_str());
    if (!handle) throw std::runtime_error("ONNX Runtime DLL could not be loaded");
    auto apiBase = reinterpret_cast<const OrtApiBase* (*)()>(
            GetProcAddress(handle, "OrtGetApiBase"));
#else
    void* handle = dlopen(runtime, RTLD_NOW | RTLD_LOCAL);
    if (!handle) throw std::runtime_error("ONNX Runtime shared library could not be loaded");
    auto apiBase = reinterpret_cast<const OrtApiBase* (*)()>(dlsym(handle, "OrtGetApiBase"));
#endif
    const OrtApi* api = apiBase ? apiBase()->GetApi(ORT_API_VERSION) : nullptr;
    if (!api) return nullptr;
    cachedPath = runtime;
    cachedApi = api;
    return api;
}

struct Inference {
    explicit Inference(const OrtApi& api) : api(api) {}
    ~Inference() {
        if (in) api.ReleaseValue(in);
        if (memory) api.ReleaseMemoryInfo(memory);
        if (session) api.ReleaseSession(session);
        if (options) api.ReleaseSessionOptions(options);
        if (env) api.ReleaseEnv(env);
    }

    void check(OrtStatus* status) {
        if (!status) return;
        std::string message(api.GetErrorMessage(status));
        api.ReleaseStatus(status);
        throw std::runtime_error(message);
    }

    const OrtApi& api;
    OrtEnv* env = nullptr;
    OrtSessionOptions* options = nullptr;
    OrtSession* session = nullptr;
    OrtMemoryInfo* memory = nullptr;
    OrtValue* in = nullptr;
};

struct ScopedOrtTypeInfo {
    const OrtApi& api;
    OrtTypeInfo* ptr = nullptr;
    explicit ScopedOrtTypeInfo(const OrtApi& api) : api(api) {}
    ~ScopedOrtTypeInfo() { if (ptr) api.ReleaseTypeInfo(ptr); }
};

struct ScopedOrtValue {
    const OrtApi& api;
    OrtValue* ptr = nullptr;
    explicit ScopedOrtValue(const OrtApi& api) : api(api) {}
    ~ScopedOrtValue() { if (ptr) api.ReleaseValue(ptr); }
};

struct ScopedOrtTensorTypeInfo {
    const OrtApi& api;
    OrtTensorTypeAndShapeInfo* ptr = nullptr;
    explicit ScopedOrtTensorTypeInfo(const OrtApi& api) : api(api) {}
    ~ScopedOrtTensorTypeInfo() { if (ptr) api.ReleaseTensorTypeAndShapeInfo(ptr); }
};

struct ScopedOrtString {
    OrtAllocator* allocator = nullptr;
    char* ptr = nullptr;
    explicit ScopedOrtString(OrtAllocator* alloc) : allocator(alloc) {}
    ~ScopedOrtString() {
        if (allocator && ptr) allocator->Free(allocator, ptr);
    }
};

OnnxTensorSpec readTensorSpec(const OrtApi& api, OrtAllocator* allocator, OrtSession* session,
                              size_t index, bool isInput) {
    ScopedOrtString name(allocator);
    ScopedOrtTypeInfo typeInfo(api);
    auto check = [&api](OrtStatus* status) {
        if (!status) return;
        std::string message(api.GetErrorMessage(status));
        api.ReleaseStatus(status);
        throw std::runtime_error(message);
    };
    if (isInput) {
        check(api.SessionGetInputName(session, index, allocator, &name.ptr));
        check(api.SessionGetInputTypeInfo(session, index, &typeInfo.ptr));
    } else {
        check(api.SessionGetOutputName(session, index, allocator, &name.ptr));
        check(api.SessionGetOutputTypeInfo(session, index, &typeInfo.ptr));
    }
    const OrtTensorTypeAndShapeInfo* tensorInfo = nullptr;
    check(api.CastTypeInfoToTensorInfo(typeInfo.ptr, &tensorInfo));
    if (!tensorInfo) throw std::runtime_error("ONNX model port is not a tensor");
    ONNXTensorElementDataType elemType = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
    check(api.GetTensorElementType(tensorInfo, &elemType));
    if (elemType != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
        throw std::runtime_error("ONNX separation tensor must be float32");
    }
    size_t dimCount = 0;
    check(api.GetDimensionsCount(tensorInfo, &dimCount));
    std::vector<int64_t> dims(dimCount);
    if (dimCount > 0) {
        check(api.GetDimensions(tensorInfo, dims.data(), dimCount));
    }
    return OnnxTensorSpec{name.ptr ? std::string(name.ptr) : std::string(), std::move(dims)};
}

OnnxSeparationPlan probeModelPlan(const OrtApi& api, OrtSession* session, const char* modelId) {
    auto check = [&api](OrtStatus* status) {
        if (!status) return;
        std::string message(api.GetErrorMessage(status));
        api.ReleaseStatus(status);
        throw std::runtime_error(message);
    };
    OrtAllocator* allocator = nullptr;
    check(api.GetAllocatorWithDefaultOptions(&allocator));
    size_t inputCount = 0;
    size_t outputCount = 0;
    check(api.SessionGetInputCount(session, &inputCount));
    check(api.SessionGetOutputCount(session, &outputCount));
    if (inputCount < 1 || outputCount < 1) {
        throw std::runtime_error("ONNX separation model must declare at least 1 input and 1 output");
    }
    OnnxTensorSpec inputSpec = readTensorSpec(api, allocator, session, 0, true);
    std::vector<OnnxTensorSpec> outputSpecs;
    outputSpecs.reserve(outputCount);
    for (size_t i = 0; i < outputCount; ++i) {
        outputSpecs.push_back(readTensorSpec(api, allocator, session, i, false));
    }
    return resolveOnnxSeparationPlan(inputSpec, outputSpecs, modelId);
}

} // namespace

bool kWinAudioGenerateAccompanimentForModel(
    const char* runtime,
    const char* model,
    const char* modelId,
    const char* original,
    KWinDemucsProgress progress,
    KWinSeparationWritePcm writePcm,
    void* context,
    char* error,
    uint32_t errorCapacity) {
    try {
        if (!model || !original || !writePcm) {
            throw std::runtime_error("Invalid separation arguments");
        }
        const OrtApi* api = resolveOrtApi(runtime);
        if (!api) throw std::runtime_error("ONNX Runtime API version mismatch");

        Engine source(original);
        Inference inference(*api);
        inference.check(api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "KareokeSeparation", &inference.env));
        inference.check(api->CreateSessionOptions(&inference.options));
        int intraThreads = std::clamp(static_cast<int>(std::thread::hardware_concurrency() / 2), 2, 4);
        inference.check(api->SetIntraOpNumThreads(inference.options, intraThreads));
        inference.check(api->SetInterOpNumThreads(inference.options, 1));
        inference.check(api->SetSessionGraphOptimizationLevel(inference.options, ORT_ENABLE_ALL));
        inference.check(api->DisableCpuMemArena(inference.options));
        inference.check(api->DisableMemPattern(inference.options));
#ifdef _WIN32
        std::wstring wideModel = utf8ToWide(model);
        if (wideModel.empty()) throw std::runtime_error("Invalid ONNX model path");
        inference.check(api->CreateSession(inference.env, wideModel.c_str(),
                                           inference.options, &inference.session));
#else
        inference.check(api->CreateSession(inference.env, model,
                                           inference.options, &inference.session));
#endif
        inference.check(api->CreateCpuMemoryInfo(OrtDeviceAllocator, OrtMemTypeDefault, &inference.memory));

        const OnnxSeparationPlan plan = probeModelPlan(*api, inference.session, modelId);
        const int64_t segment = plan.segmentSamples;
        VocalSeparation separation(source.sampleRate, source.sourceChannels, source.totalPCMFrames,
                [&source](uint64_t frame, uint64_t count, float* samples) {
                    if (frame != source.sourceCursor && !source.seek(frame)) return false;
                    source.sourceCursor = frame;
                    const uint64_t decoded = source.readFrames(samples, count);
                    source.sourceCursor += decoded;
                    return decoded == count;
                },
                static_cast<int>(segment));
        std::vector<float> input(static_cast<size_t>(2) * segment);
        std::vector<float> instrumentalPlanar(static_cast<size_t>(2) * segment);
        const int64_t inShape[] = {1, 2, segment};
        inference.check(api->CreateTensorWithDataAsOrtValue(
                inference.memory, input.data(), input.size() * sizeof(float),
                inShape, 3, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inference.in));

        const char* inName = plan.inputName.c_str();
        const char* outName = plan.outputName.c_str();
        const OrtValue* tensorIn = inference.in;
        std::vector<int16_t> samples(static_cast<size_t>(separation.maxOutputFrames()) * source.sourceChannels);
        uint64_t completed = 0;
        while ((!progress || progress(completed, source.totalPCMFrames, context)) &&
               separation.prepareSegment(input.data())) {
            ScopedOrtValue chunkOut(*api);
            inference.check(api->Run(inference.session, nullptr, &inName, &tensorIn, 1,
                                     &outName, 1, &chunkOut.ptr));
            if (progress && !progress(completed, source.totalPCMFrames, context)) return false;
            if (!chunkOut.ptr) throw std::runtime_error("ONNX Runtime returned null output");

            ScopedOrtTensorTypeInfo outInfo(*api);
            inference.check(api->GetTensorTypeAndShape(chunkOut.ptr, &outInfo.ptr));
            ONNXTensorElementDataType outType = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
            inference.check(api->GetTensorElementType(outInfo.ptr, &outType));
            if (outType != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
                throw std::runtime_error("ONNX separation output tensor is not float32");
            }
            size_t dimCount = 0;
            inference.check(api->GetDimensionsCount(outInfo.ptr, &dimCount));
            std::vector<int64_t> actualDims(dimCount);
            if (dimCount > 0) {
                inference.check(api->GetDimensions(outInfo.ptr, actualDims.data(), dimCount));
            }
            const OnnxOutputMode effectiveMode = resolveOutputModeForLayout(
                    actualDims, plan.outputName, static_cast<int>(segment));
            size_t elemCount = 0;
            inference.check(api->GetTensorShapeElementCount(outInfo.ptr, &elemCount));
            const size_t needed = requiredOutputFloats(effectiveMode, static_cast<int>(segment));
            if (elemCount < needed) {
                throw std::runtime_error("ONNX separation output tensor element count too small");
            }

            float* outPtr = nullptr;
            inference.check(api->GetTensorMutableData(chunkOut.ptr, reinterpret_cast<void**>(&outPtr)));
            extractInstrumentalPlanar(effectiveMode, input.data(), outPtr,
                                      static_cast<int>(segment), instrumentalPlanar.data());

            const int frames = separation.renderInstrumental(instrumentalPlanar.data(), samples.data());
            if (frames > 0) {
                if (!writePcm(samples.data(), static_cast<uint32_t>(frames),
                              static_cast<uint32_t>(source.sourceChannels),
                              static_cast<uint32_t>(source.sampleRate),
                              source.totalPCMFrames, context)) {
                    throw std::runtime_error("Failed to write separated FLAC frames");
                }
            }
            completed += static_cast<uint64_t>(frames);
        }
        if (progress && !progress(completed, source.totalPCMFrames, context)) return false;
        if (completed != source.totalPCMFrames) throw std::runtime_error("Backing track frame count differs");
        return true;
    } catch (const std::exception& failure) {
        if (error && errorCapacity) std::snprintf(error, errorCapacity, "%s", failure.what());
        return false;
    }
}
#else
bool kWinAudioGenerateAccompanimentForModel(
    const char* /*runtime*/,
    const char* /*model*/,
    const char* /*modelId*/,
    const char* /*original*/,
    KWinDemucsProgress /*progress*/,
    KWinSeparationWritePcm /*writePcm*/,
    void* /*context*/,
    char* error,
    uint32_t errorCapacity) {
    if (error && errorCapacity) {
        std::snprintf(error, errorCapacity,
                      "ONNX Runtime C API headers were not configured at build time");
    }
    return false;
}
#endif

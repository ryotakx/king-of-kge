#include "AudioBridge.h"
#define DR_FLAC_IMPLEMENTATION
#include "engine.hpp"
#include "vocal_separation.h"
#include <TargetConditionals.h>
#include <algorithm>
#include <atomic>
#include <mutex>
#include <onnxruntime_c_api.h>
#include <string>
#include <thread>
#if !TARGET_OS_IPHONE
#include <dlfcn.h>
#endif

struct KAudioEngine {
    explicit KAudioEngine(const char* path) : engine(path) {}
    Engine engine;
};

KAudioEngine* kAudioOpen(const char* path, KAudioInfo* info) {
    try {
        auto audio = std::make_unique<KAudioEngine>(path);
        const auto& engine = audio->engine;
        *info = {static_cast<uint32_t>(engine.sampleRate),
                 static_cast<uint32_t>(engine.sourceChannels), engine.totalPCMFrames};
        return audio.release();
    } catch (...) { return nullptr; }
}

void kAudioClose(KAudioEngine* audio) { delete audio; }

bool kAudioValidate(KAudioEngine* audio) {
    try {
        auto& engine = audio->engine;
        if (!engine.seek(0)) return false;
        std::array<float, BLOCK * 2> samples;
        engine.sourceCursor = 0;
        while (engine.sourceCursor < engine.totalPCMFrames) {
            auto count = std::min<uint64_t>(BLOCK, engine.totalPCMFrames - engine.sourceCursor);
            if (engine.readFrames(samples.data(), count) != count) return false;
            engine.sourceCursor += count;
        }
        return true;
    } catch (...) { return false; }
}

bool kAudioValidateCompanion(const char* path, KAudioInfo info) {
    if (info.channels < 1 || info.channels > 2) return false;
    try {
        AccompanimentSource(path, info.sampleRate, info.channels, info.frames).validate();
        return true;
    } catch (...) { return false; }
}

bool kAudioAttach(KAudioEngine* audio, const char* path) {
    try {
        audio->engine.attachAccompaniment(path);
        return true;
    } catch (...) { return false; }
}

void kAudioSetMix(KAudioEngine* audio, float mix) {
    audio->engine.setAccompanimentMix(mix);
}

void kAudioSetVocalSolo(KAudioEngine* audio, bool enabled) {
    audio->engine.setVocalSolo(enabled);
}

bool kAudioSetPitchAndSpeed(KAudioEngine* audio, double pitch, double speed) {
    try {
        audio->engine.setPitchAndSpeed(pitch, speed);
        return true;
    } catch (...) { return false; }
}

bool kAudioConfigure(KAudioEngine* audio, uint64_t start, uint64_t end,
                     double pitch, double speed) {
    try {
        audio->engine.configure(start, end, pitch, speed);
        return true;
    } catch (...) { return false; }
}

int kAudioRender(KAudioEngine* audio, float* stereo) {
    try { return audio->engine.render(stereo); }
    catch (...) { return -2; }
}

struct KAudioRing {
    static constexpr uint64_t capacity = BLOCK * 8;
    std::array<float, capacity * 2> samples;
    std::atomic<uint64_t> produced{0};
    std::atomic<uint64_t> consumed{0};
};

static_assert(std::atomic<uint64_t>::is_always_lock_free);

KAudioRing* kAudioRingOpen() { return new (std::nothrow) KAudioRing; }

void kAudioRingClose(KAudioRing* ring) { delete ring; }

int kAudioRingFill(KAudioRing* ring, KAudioEngine* audio) {
    auto write = ring->produced.load(std::memory_order_relaxed);
    auto read = ring->consumed.load(std::memory_order_acquire);
    std::array<float, BLOCK * 2> block;
    while (write - read <= KAudioRing::capacity - BLOCK) {
        int frames = kAudioRender(audio, block.data());
        if (frames < 0) return frames;
        for (int i = 0; i < frames; ++i) {
            auto offset = (write + i) % KAudioRing::capacity * 2;
            ring->samples[offset] = block[i * 2];
            ring->samples[offset + 1] = block[i * 2 + 1];
        }
        write += frames;
        ring->produced.store(write, std::memory_order_release);
    }
    return 0;
}

uint64_t kAudioRingConsumed(const KAudioRing* ring) {
    return ring->consumed.load(std::memory_order_acquire);
}

bool kAudioRingIsEmpty(const KAudioRing* ring) {
    return ring->consumed.load(std::memory_order_acquire) ==
           ring->produced.load(std::memory_order_acquire);
}

void kAudioRingConsume(KAudioRing* ring, AudioBufferList* output, uint32_t frames) {
    if (output->mNumberBuffers != 2) {
        for (unsigned i = 0; i < output->mNumberBuffers; ++i) {
            auto buffer = output->mBuffers[i];
            if (buffer.mData) std::memset(buffer.mData, 0, buffer.mDataByteSize);
        }
        return;
    }
    auto read = ring->consumed.load(std::memory_order_relaxed);
    auto write = ring->produced.load(std::memory_order_acquire);
    auto count = std::min<uint64_t>(frames, write - read);
    auto left = static_cast<float*>(output->mBuffers[0].mData);
    auto right = static_cast<float*>(output->mBuffers[1].mData);
    if (!left || !right) return;
    for (uint64_t i = 0; i < count; ++i) {
        auto offset = (read + i) % KAudioRing::capacity * 2;
        left[i] = ring->samples[offset];
        right[i] = ring->samples[offset + 1];
    }
    std::fill(left + count, left + frames, 0.0f);
    std::fill(right + count, right + frames, 0.0f);
    ring->consumed.store(read + count, std::memory_order_release);
}

namespace {
const OrtApi* resolveOrtApi(const char* runtime) {
#if TARGET_OS_IPHONE
    (void)runtime;
    const OrtApiBase* apiBase = OrtGetApiBase();
    return apiBase ? apiBase->GetApi(ORT_API_VERSION) : nullptr;
#else
    if (!runtime || !runtime[0]) return nullptr;
    static std::mutex mutex;
    static std::string cachedPath;
    static const OrtApi* cachedApi = nullptr;
    std::lock_guard<std::mutex> lock(mutex);
    if (cachedApi && cachedPath == runtime) return cachedApi;
    void* handle = dlopen(runtime, RTLD_NOW | RTLD_LOCAL);
    if (!handle) throw std::runtime_error("ONNX Runtime could not be loaded");
    auto apiBase = reinterpret_cast<const OrtApiBase* (*)()>(dlsym(handle, "OrtGetApiBase"));
    const OrtApi* api = apiBase ? apiBase()->GetApi(ORT_API_VERSION) : nullptr;
    if (!api) return nullptr;
    cachedPath = runtime;
    cachedApi = api;
    return api;
#endif
}

struct Inference {
    explicit Inference(const OrtApi& api) : api(api) {}
    ~Inference() {
        if (in) api.ReleaseValue(in);
        if (out) api.ReleaseValue(out);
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
    OrtValue* out = nullptr;
};

void checkAudio(OSStatus status, const char* operation) {
    if (status != noErr) throw std::runtime_error(std::string(operation) + " (" + std::to_string(status) + ")");
}

class FlacWriter {
    ExtAudioFileRef file = nullptr;

public:
    ~FlacWriter() { if (file) ExtAudioFileDispose(file); }

    void open(const char* path, int rate, int channels) {
        auto url = CFURLCreateFromFileSystemRepresentation(nullptr,
                reinterpret_cast<const UInt8*>(path), std::strlen(path), false);
        if (!url) throw std::runtime_error("Invalid backing track destination");
        AudioStreamBasicDescription output{};
        output.mSampleRate = rate;
        output.mFormatID = kAudioFormatFLAC;
        output.mFormatFlags = kAppleLosslessFormatFlag_16BitSourceData;
        output.mChannelsPerFrame = channels;
        OSStatus result = ExtAudioFileCreateWithURL(url, kAudioFileFLACType, &output, nullptr,
                                                    kAudioFileFlags_EraseFile, &file);
        CFRelease(url);
        checkAudio(result, "Cannot create FLAC");
        AudioStreamBasicDescription input{};
        input.mSampleRate = rate;
        input.mFormatID = kAudioFormatLinearPCM;
        input.mFormatFlags = kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked;
        input.mBitsPerChannel = 16;
        input.mChannelsPerFrame = channels;
        input.mFramesPerPacket = 1;
        input.mBytesPerFrame = input.mBytesPerPacket = channels * sizeof(int16_t);
        checkAudio(ExtAudioFileSetProperty(file, kExtAudioFileProperty_ClientDataFormat, sizeof(input), &input),
                   "Cannot initialize FLAC encoder");
    }

    void write(int16_t* samples, uint32_t frames, uint32_t channels) {
        AudioBufferList buffer{};
        buffer.mNumberBuffers = 1;
        buffer.mBuffers[0] = {channels, frames * channels * static_cast<uint32_t>(sizeof(int16_t)), samples};
        checkAudio(ExtAudioFileWrite(file, frames, &buffer), "Cannot write FLAC");
    }

    void finish() {
        auto writing = file;
        file = nullptr;
        checkAudio(ExtAudioFileDispose(writing), "Cannot finish FLAC");
    }
};
}

bool kAudioGenerateAccompaniment(const char* runtime, const char* model, const char* original,
                                 const char* destination, KDemucsProgress progress, void* context,
                                 char* error, uint32_t errorCapacity) {
    try {
        const OrtApi* api = resolveOrtApi(runtime);
        if (!api) throw std::runtime_error("ONNX Runtime API version mismatch");

        Engine source(original);
        VocalSeparation separation(source.sampleRate, source.sourceChannels, source.totalPCMFrames,
                [&source](uint64_t frame, uint64_t count, float* samples) {
                    if (frame != source.sourceCursor && !source.seek(frame)) return false;
                    source.sourceCursor = frame;
                    const uint64_t decoded = source.readFrames(samples, count);
                    source.sourceCursor += decoded;
                    return decoded == count;
                });
        constexpr int64_t segment = VocalSeparation::DemucsSamples;
        std::vector<float> input(2 * segment), output(8 * segment);
        Inference inference(*api);
        inference.check(api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "KareokeDemucs", &inference.env));
        inference.check(api->CreateSessionOptions(&inference.options));
        int intraThreads = std::clamp(static_cast<int>(std::thread::hardware_concurrency() / 2), 2, 4);
        inference.check(api->SetIntraOpNumThreads(inference.options, intraThreads));
        inference.check(api->SetInterOpNumThreads(inference.options, 1));
        inference.check(api->SetSessionGraphOptimizationLevel(inference.options, ORT_ENABLE_ALL));
        inference.check(api->DisableCpuMemArena(inference.options));
        inference.check(api->DisableMemPattern(inference.options));
        inference.check(api->CreateSession(inference.env, model, inference.options, &inference.session));
        inference.check(api->CreateCpuMemoryInfo(OrtDeviceAllocator, OrtMemTypeDefault, &inference.memory));
        const int64_t inShape[] = {1, 2, segment};
        const int64_t outShape[] = {1, 4, 2, segment};
        inference.check(api->CreateTensorWithDataAsOrtValue(inference.memory, input.data(), input.size() * sizeof(float),
                           inShape, 3, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inference.in));
        inference.check(api->CreateTensorWithDataAsOrtValue(inference.memory, output.data(), output.size() * sizeof(float),
                           outShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inference.out));
        const char* inName = "mix";
        const char* outName = "stems";
        const OrtValue* tensorIn = inference.in;
        FlacWriter writer;
        writer.open(destination, source.sampleRate, source.sourceChannels);
        std::vector<int16_t> samples(separation.maxDemucsOutputFrames() * source.sourceChannels);
        uint64_t completed = 0;
        while ((!progress || progress(completed, source.totalPCMFrames, context)) && separation.prepareDemucs(input.data())) {
            inference.check(api->Run(inference.session, nullptr, &inName, &tensorIn, 1, &outName, 1, &inference.out));
            if (progress && !progress(completed, source.totalPCMFrames, context)) return false;
            const int frames = separation.renderDemucs(output.data(), samples.data());
            if (frames > 0) writer.write(samples.data(), frames, source.sourceChannels);
            completed += frames;
        }
        if (progress && !progress(completed, source.totalPCMFrames, context)) return false;
        if (completed != source.totalPCMFrames) throw std::runtime_error("Backing track frame count differs");
        writer.finish();
        return true;
    } catch (const std::exception& failure) {
        if (error && errorCapacity) std::snprintf(error, errorCapacity, "%s", failure.what());
        return false;
    }
}

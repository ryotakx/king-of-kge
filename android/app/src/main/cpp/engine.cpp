#include <jni.h>
#define DR_FLAC_IMPLEMENTATION
#include "engine.hpp"
#include "vocal_separation.h"

static void error(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

struct SeparationEngine {
    Engine source;
    VocalSeparation separation;

    explicit SeparationEngine(const char* path)
            : source(path), separation(source.sampleRate, source.sourceChannels,
                  source.totalPCMFrames, [this](uint64_t start, uint64_t count, float* output) {
                      if (start != source.sourceCursor && !source.seek(start)) return false;
                      source.sourceCursor = start;
                      const uint64_t frames = source.readFrames(output, count);
                      source.sourceCursor += frames;
                      return frames == count;
                  }) {}
};

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kareoke_prototype_NativeVocalSeparation_open(JNIEnv* env, jclass, jstring path) {
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (!chars) return 0;
    SeparationEngine* result = nullptr;
    try {
        result = new SeparationEngine(chars);
    } catch (const std::exception& ex) {
        error(env, ex.what());
    }
    env->ReleaseStringUTFChars(path, chars);
    return reinterpret_cast<jlong>(result);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_kareoke_prototype_NativeVocalSeparation_prepare(
        JNIEnv* env, jclass, jlong handle, jobject input) {
    auto* tensor = static_cast<float*>(env->GetDirectBufferAddress(input));
    if (!tensor || env->GetDirectBufferCapacity(input) < VocalSeparation::TensorSamples * sizeof(float)) {
        error(env, "Invalid separation input buffer");
        return false;
    }
    try {
        return reinterpret_cast<SeparationEngine*>(handle)->separation.prepare(tensor);
    } catch (const std::exception& ex) {
        error(env, ex.what());
        return false;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_kareoke_prototype_NativeVocalSeparation_prepareDemucs(
        JNIEnv* env, jclass, jlong handle, jobject input) {
    auto* tensor = static_cast<float*>(env->GetDirectBufferAddress(input));
    if (!tensor || env->GetDirectBufferCapacity(input) < 2LL * VocalSeparation::DemucsSamples * sizeof(float)) {
        error(env, "Invalid Demucs input buffer");
        return false;
    }
    try {
        return reinterpret_cast<SeparationEngine*>(handle)->separation.prepareDemucs(tensor);
    } catch (const std::exception& ex) {
        error(env, ex.what());
        return false;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kareoke_prototype_NativeVocalSeparation_renderDemucs(
        JNIEnv* env, jclass, jlong handle, jobject output, jobject pcm) {
    auto* engine = reinterpret_cast<SeparationEngine*>(handle);
    auto* tensor = static_cast<float*>(env->GetDirectBufferAddress(output));
    auto* samples = static_cast<int16_t*>(env->GetDirectBufferAddress(pcm));
    const jlong bytes = engine->separation.maxDemucsOutputFrames() * engine->source.sourceChannels * 2;
    if (!tensor || !samples || env->GetDirectBufferCapacity(pcm) < bytes ||
            env->GetDirectBufferCapacity(output) < 8LL * VocalSeparation::DemucsSamples * sizeof(float)) {
        error(env, "Invalid Demucs output buffers");
        return 0;
    }
    try {
        return engine->separation.renderDemucs(tensor, samples);
    } catch (const std::exception& ex) {
        error(env, ex.what());
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kareoke_prototype_NativeVocalSeparation_render(
        JNIEnv* env, jclass, jlong handle, jobject output, jobject pcm) {
    auto* engine = reinterpret_cast<SeparationEngine*>(handle);
    auto* tensor = static_cast<float*>(env->GetDirectBufferAddress(output));
    auto* samples = static_cast<int16_t*>(env->GetDirectBufferAddress(pcm));
    const jlong bytes = engine->separation.maxOutputFrames() * engine->source.sourceChannels * 2;
    if (!tensor || !samples || env->GetDirectBufferCapacity(pcm) < bytes ||
            env->GetDirectBufferCapacity(output) < VocalSeparation::TensorSamples * sizeof(float)) {
        error(env, "Invalid separation output buffers");
        return 0;
    }
    try {
        return engine->separation.render(tensor, samples);
    } catch (const std::exception& ex) {
        error(env, ex.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeVocalSeparation_close(JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<SeparationEngine*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kareoke_prototype_NativeEngine_open(JNIEnv* env, jclass, jstring path) {
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (!chars) return 0;
    try {
        auto* engine = new Engine(chars);
        env->ReleaseStringUTFChars(path, chars);
        return reinterpret_cast<jlong>(engine);
    } catch (const std::exception& ex) {
        env->ReleaseStringUTFChars(path, chars);
        error(env, ex.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_validateAccompaniment(
        JNIEnv* env, jclass, jstring path, jint rate, jint channels, jlong frames) {
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (!chars) return;
    try {
        AccompanimentSource(chars, rate, channels, frames).validate();
    } catch (const std::exception& ex) {
        error(env, ex.what());
    }
    env->ReleaseStringUTFChars(path, chars);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_attachAccompaniment(
        JNIEnv* env, jclass, jlong handle, jstring path) {
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (!chars) return;
    try {
        reinterpret_cast<Engine*>(handle)->attachAccompaniment(chars);
    } catch (const std::exception& ex) {
        error(env, ex.what());
    }
    env->ReleaseStringUTFChars(path, chars);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_kareoke_prototype_NativeEngine_hasAccompaniment(JNIEnv*, jclass, jlong handle) {
    return reinterpret_cast<Engine*>(handle)->accompaniment != nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_selectAccompaniment(
        JNIEnv*, jclass, jlong handle, jboolean selected) {
    reinterpret_cast<Engine*>(handle)->setAccompanimentMix(selected ? 1.0f : 0.0f);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_setAccompanimentMix(
        JNIEnv*, jclass, jlong handle, jfloat mix) {
    reinterpret_cast<Engine*>(handle)->setAccompanimentMix(mix);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_configure(
        JNIEnv* env, jclass, jlong handle, jlong start, jlong end,
        jdouble pitch, jdouble speed) {
    try {
        reinterpret_cast<Engine*>(handle)->configure(start, end, pitch, speed);
    } catch (const std::exception& ex) {
        error(env, ex.what());
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kareoke_prototype_NativeEngine_rate(JNIEnv*, jclass, jlong handle) {
    return reinterpret_cast<Engine*>(handle)->sampleRate;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kareoke_prototype_NativeEngine_channels(JNIEnv*, jclass, jlong handle) {
    return reinterpret_cast<Engine*>(handle)->sourceChannels;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kareoke_prototype_NativeEngine_totalFrames(
        JNIEnv*, jclass, jlong handle) {
    return static_cast<jlong>(
            reinterpret_cast<Engine*>(handle)->totalPCMFrames);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_stats(
        JNIEnv* env, jclass, jlong handle, jlongArray values) {
    auto* engine = reinterpret_cast<Engine*>(handle);
    jlong stats[] = {
            static_cast<jlong>(engine->inputFrames),
            static_cast<jlong>(engine->outputFrames),
            static_cast<jlong>(engine->processNanos),
            static_cast<jlong>(engine->maxProcessNanos),
            static_cast<jlong>(engine->decodeNanos)
    };
    env->SetLongArrayRegion(values, 0, 5, stats);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kareoke_prototype_NativeEngine_render(
        JNIEnv* env, jclass, jlong handle, jfloatArray output) {
    try {
        std::array<float, BLOCK * 2> samples;
        int frames = reinterpret_cast<Engine*>(handle)->render(samples.data());
        if (frames > 0) env->SetFloatArrayRegion(output, 0, frames * 2, samples.data());
        return frames;
    } catch (const std::exception& ex) {
        error(env, ex.what());
        return -1;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kareoke_prototype_NativeEngine_close(
        JNIEnv*, jclass, jlong handle) {
    delete reinterpret_cast<Engine*>(handle);
}

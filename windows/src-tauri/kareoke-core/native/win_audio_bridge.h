#ifndef KAREOKE_WIN_AUDIO_BRIDGE_H
#define KAREOKE_WIN_AUDIO_BRIDGE_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct KWinAudioEngine KWinAudioEngine;
typedef struct KWinAudioRing KWinAudioRing;

typedef struct KWinAudioInfo {
    uint32_t sampleRate;
    uint32_t channels;
    uint64_t frames;
} KWinAudioInfo;

KWinAudioEngine* kWinAudioOpen(const char* path, KWinAudioInfo* info);
void kWinAudioClose(KWinAudioEngine* audio);
bool kWinAudioValidate(KWinAudioEngine* audio);
bool kWinAudioValidateCompanion(const char* path, KWinAudioInfo info);
bool kWinAudioAttach(KWinAudioEngine* audio, const char* path);
void kWinAudioSetMix(KWinAudioEngine* audio, float mix);
void kWinAudioSetVocalSolo(KWinAudioEngine* audio, bool enabled);
bool kWinAudioSetPitchAndSpeed(KWinAudioEngine* audio, double pitch, double speed);
bool kWinAudioConfigure(KWinAudioEngine* audio, uint64_t start, uint64_t end,
                        double pitch, double speed);
int kWinAudioRender(KWinAudioEngine* audio, float* stereo1024);

KWinAudioRing* kWinAudioRingOpen(void);
void kWinAudioRingClose(KWinAudioRing* ring);
void kWinAudioRingReset(KWinAudioRing* ring);
int kWinAudioRingFill(KWinAudioRing* ring, KWinAudioEngine* audio);
uint64_t kWinAudioRingConsumed(const KWinAudioRing* ring);
bool kWinAudioRingIsEmpty(const KWinAudioRing* ring);
void kWinAudioRingConsumeInterleaved(KWinAudioRing* ring, float* output, uint32_t frames);

typedef bool (*KWinDemucsProgress)(uint64_t completed, uint64_t total, void* context);
typedef bool (*KWinSeparationWritePcm)(const int16_t* samples, uint32_t frames,
                                       uint32_t channels, uint32_t sampleRate,
                                       uint64_t totalFrames, void* context);

bool kWinAudioGenerateAccompanimentForModel(
    const char* runtime,
    const char* model,
    const char* modelId,
    const char* original,
    KWinDemucsProgress progress,
    KWinSeparationWritePcm writePcm,
    void* context,
    char* error,
    uint32_t errorCapacity);

#ifdef __cplusplus
}
#endif

#endif

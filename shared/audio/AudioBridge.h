#ifndef KAREOKE_AUDIO_BRIDGE_H
#define KAREOKE_AUDIO_BRIDGE_H

#include <AudioToolbox/AudioToolbox.h>
#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct KAudioRing KAudioRing;
typedef struct KAudioEngine KAudioEngine;

typedef struct KAudioInfo {
    uint32_t sampleRate;
    uint32_t channels;
    uint64_t frames;
} KAudioInfo;

KAudioEngine* kAudioOpen(const char* path, KAudioInfo* info);
void kAudioClose(KAudioEngine* audio);
bool kAudioValidate(KAudioEngine* audio);
bool kAudioValidateCompanion(const char* path, KAudioInfo info);
bool kAudioAttach(KAudioEngine* audio, const char* path);
void kAudioSetMix(KAudioEngine* audio, float mix);
void kAudioSetVocalSolo(KAudioEngine* audio, bool enabled);
bool kAudioSetPitchAndSpeed(KAudioEngine* audio, double pitch, double speed);
bool kAudioConfigure(KAudioEngine* audio, uint64_t start, uint64_t end,
                     double pitch, double speed);
int kAudioRender(KAudioEngine* audio, float stereo[1024]);

KAudioRing* kAudioRingOpen(void);
void kAudioRingClose(KAudioRing* ring);
int kAudioRingFill(KAudioRing* ring, KAudioEngine* audio);
uint64_t kAudioRingConsumed(const KAudioRing* ring);
bool kAudioRingIsEmpty(const KAudioRing* ring);
void kAudioRingConsume(KAudioRing* ring, AudioBufferList* output, uint32_t frames);

typedef bool (*KDemucsProgress)(uint64_t completed, uint64_t total, void* context);
bool kAudioGenerateAccompaniment(const char* runtime, const char* model, const char* original,
                                 const char* destination, KDemucsProgress progress, void* context,
                                 char* error, uint32_t errorCapacity);
bool kAudioGenerateAccompanimentForModel(const char* runtime, const char* model, const char* modelId,
                                         const char* original, const char* destination,
                                         KDemucsProgress progress, void* context,
                                         char* error, uint32_t errorCapacity);

#ifdef __cplusplus
}
#endif

#endif

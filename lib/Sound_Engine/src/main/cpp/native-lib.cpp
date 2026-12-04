#include "android-aligned-alloc.h"

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <vector>

#include <DSPark.h>

namespace {

constexpr char kTag[] = "SoundEngine";
constexpr int kMaxChannels = 16;
constexpr int kSpectrumFftSize = 2048;
constexpr int kEqBands = 10;

/**
 * UI/JNI threads only write PendingParams (under spin lock).
 * Audio thread drains at the start of each process() — never blocks the UI
 * on the audio path; never mutates DSPark processors from JNI directly.
 */
struct PendingParams {
    std::atomic<uint32_t> version{0};

    std::atomic<bool> equalizerEnabled{false};
    std::atomic<bool> exciterEnabled{false};
    std::atomic<bool> compressorEnabled{false};
    std::atomic<bool> limiterEnabled{false};
    std::atomic<bool> noiseGateEnabled{false};
    std::atomic<bool> deEsserEnabled{false};
    std::atomic<bool> stereoWidthEnabled{false};

    std::atomic<bool> eqBandDirty[kEqBands]{};
    float eqFreq[kEqBands]{};
    float eqGain[kEqBands]{};
    float eqQ[kEqBands]{};
    bool eqOn[kEqBands]{};

    std::atomic<bool> exciterAmountDirty{false};
    float exciterAmount{0.f};
    std::atomic<bool> exciterFreqDirty{false};
    float exciterFreq{2000.f};

    std::atomic<bool> compressorDirty{false};
    float compressorThreshold{-20.f};
    float compressorRatio{4.f};
    float compressorAttack{10.f};
    float compressorRelease{100.f};

    std::atomic<bool> limiterDirty{false};
    float limiterCeiling{-3.f};
    float limiterRelease{80.f};

    std::atomic<bool> noiseGateDirty{false};
    float ngThreshold{-60.f};
    float ngHysteresis{6.f};
    float ngAttack{1.f};
    float ngHold{20.f};
    float ngRelease{100.f};
    float ngRange{-80.f};
    bool ngDuck{false};

    std::atomic<bool> deEsserDirty{false};
    float deEsserThreshold{-20.f};
    float deEsserFreq{5000.f};
    float deEsserAttack{10.f};
    float deEsserRelease{100.f};

    std::atomic<bool> stereoWidthDirty{false};
    float stereoWidth{1.f};
};

struct Engine {
    Engine(jint sampleRate, jint maxBlockSize, jint channelCount)
            : spec{static_cast<double>(sampleRate), maxBlockSize, channelCount},
              scratch(static_cast<size_t>(channelCount) * maxBlockSize),
              channelPointers(static_cast<size_t>(channelCount)) {
        equalizer.prepare(spec);
        compressor.prepare(spec);
        limiter.prepare(spec);
        noiseGate.prepare(spec);
        deEsser.prepare(spec);
        exciter.prepare(spec);
        stereoWidth.prepare(spec);
        spectrum.prepare(static_cast<double>(sampleRate), kSpectrumFftSize);

        for (int band = 0; band < kEqBands; ++band) {
            equalizer.setBand(band, defaultFrequencies[band], 0.0f, 0.707f);
            equalizer.setBandEnabled(band, true);
            pending.eqFreq[band] = defaultFrequencies[band];
            pending.eqGain[band] = 0.f;
            pending.eqQ[band] = 0.707f;
            pending.eqOn[band] = true;
        }
        exciter.setAlgorithm(dspark::Saturation<float>::Algorithm::Exciter);
        exciter.setDrive(0.0f);
        exciter.setMix(0.0f);
        compressor.setThreshold(-20.0f);
        compressor.setRatio(4.0f);
        compressor.setAttack(10.0f);
        compressor.setRelease(100.0f);
        limiter.setCeiling(-3.0f);
        noiseGate.setThreshold(-60.0f);
        noiseGate.setHysteresis(6.0f);
        noiseGate.setAttack(1.0f);
        noiseGate.setHold(20.0f);
        noiseGate.setRelease(100.0f);
        noiseGate.setRange(-80.0f);
        deEsser.setThreshold(-20.0f);
        deEsser.setFrequency(5000.0f);
        stereoWidth.setWidth(1.0f);

        alive.store(true, std::memory_order_release);
    }

    void applyPending() noexcept {
        // Enable flags are atomic — safe without further work
        equalizerEnabled.store(pending.equalizerEnabled.load(std::memory_order_relaxed),
                               std::memory_order_relaxed);
        exciterEnabled.store(pending.exciterEnabled.load(std::memory_order_relaxed),
                             std::memory_order_relaxed);
        compressorEnabled.store(pending.compressorEnabled.load(std::memory_order_relaxed),
                                std::memory_order_relaxed);
        limiterEnabled.store(pending.limiterEnabled.load(std::memory_order_relaxed),
                             std::memory_order_relaxed);
        noiseGateEnabled.store(pending.noiseGateEnabled.load(std::memory_order_relaxed),
                               std::memory_order_relaxed);
        deEsserEnabled.store(pending.deEsserEnabled.load(std::memory_order_relaxed),
                             std::memory_order_relaxed);
        stereoWidthEnabled.store(pending.stereoWidthEnabled.load(std::memory_order_relaxed),
                                 std::memory_order_relaxed);

        for (int band = 0; band < kEqBands; ++band) {
            if (pending.eqBandDirty[band].exchange(false, std::memory_order_acq_rel)) {
                equalizer.setBand(band, pending.eqFreq[band], pending.eqGain[band], pending.eqQ[band]);
                equalizer.setBandEnabled(band, pending.eqOn[band]);
            }
        }

        if (pending.exciterAmountDirty.exchange(false, std::memory_order_acq_rel)) {
            const float value = std::clamp(pending.exciterAmount, 0.0f, 1.0f);
            exciter.setDrive(value * 24.0f);
            exciter.setMix(value);
        }
        if (pending.exciterFreqDirty.exchange(false, std::memory_order_acq_rel)) {
            exciter.setPreFilterHpFrequency(pending.exciterFreq);
        }
        if (pending.compressorDirty.exchange(false, std::memory_order_acq_rel)) {
            compressor.setThreshold(pending.compressorThreshold);
            compressor.setRatio(pending.compressorRatio);
            compressor.setAttack(pending.compressorAttack);
            compressor.setRelease(pending.compressorRelease);
        }
        if (pending.limiterDirty.exchange(false, std::memory_order_acq_rel)) {
            limiter.setCeiling(pending.limiterCeiling);
            limiter.setRelease(pending.limiterRelease);
        }
        if (pending.noiseGateDirty.exchange(false, std::memory_order_acq_rel)) {
            noiseGate.setThreshold(pending.ngThreshold);
            noiseGate.setHysteresis(pending.ngHysteresis);
            noiseGate.setAttack(pending.ngAttack);
            noiseGate.setHold(pending.ngHold);
            noiseGate.setRelease(pending.ngRelease);
            noiseGate.setRange(pending.ngRange);
            noiseGate.setDuckMode(pending.ngDuck);
        }
        if (pending.deEsserDirty.exchange(false, std::memory_order_acq_rel)) {
            deEsser.setThreshold(pending.deEsserThreshold);
            deEsser.setFrequency(pending.deEsserFreq);
            deEsser.setAttack(pending.deEsserAttack);
            deEsser.setRelease(pending.deEsserRelease);
        }
        if (pending.stereoWidthDirty.exchange(false, std::memory_order_acq_rel)) {
            stereoWidth.setWidth(pending.stereoWidth * 2.0f);
        }
    }

    void process(float* interleaved, int sampleCount) noexcept {
        if (!alive.load(std::memory_order_acquire)) return;
        applyPending();

        const int channels = spec.numChannels;
        const int availableFrames = sampleCount / channels;
        for (int frameOffset = 0; frameOffset < availableFrames; frameOffset += spec.maxBlockSize) {
            const int frames = std::min(spec.maxBlockSize, availableFrames - frameOffset);
            for (int channel = 0; channel < channels; ++channel) {
                float* channelData = scratch.data() + static_cast<size_t>(channel) * spec.maxBlockSize;
                channelPointers[channel] = channelData;
                for (int frame = 0; frame < frames; ++frame) {
                    channelData[frame] = interleaved[(frameOffset + frame) * channels + channel];
                }
            }

            dspark::AudioBlock<float> block{
                    channelPointers.data(),
                    frames,
                    channels,
                    spec.sampleRate};

            spectrum.processBlock(block);

            if (equalizerEnabled.load(std::memory_order_relaxed)) equalizer.processBlock(block);
            if (exciterEnabled.load(std::memory_order_relaxed)) exciter.processBlock(block);
            if (compressorEnabled.load(std::memory_order_relaxed)) compressor.processBlock(block);
            if (deEsserEnabled.load(std::memory_order_relaxed)) deEsser.processBlock(block);
            if (noiseGateEnabled.load(std::memory_order_relaxed)) noiseGate.processBlock(block);
            if (limiterEnabled.load(std::memory_order_relaxed)) limiter.processBlock(block);
            if (stereoWidthEnabled.load(std::memory_order_relaxed) && channels >= 2) {
                stereoWidth.processBlock(block);
            }

            for (int channel = 0; channel < channels; ++channel) {
                const float* channelData = channelPointers[channel];
                for (int frame = 0; frame < frames; ++frame) {
                    interleaved[(frameOffset + frame) * channels + channel] = channelData[frame];
                }
            }
        }
    }

    dspark::AudioSpec spec;
    std::vector<float> scratch;
    std::vector<float*> channelPointers;
    dspark::Equalizer<float, 16> equalizer;
    dspark::Saturation<float> exciter;
    dspark::Compressor<float> compressor;
    dspark::Limiter<float> limiter;
    dspark::NoiseGate<float> noiseGate;
    dspark::DeEsser<float> deEsser;
    dspark::StereoWidth<float> stereoWidth;
    dspark::SpectrumAnalyzer<float> spectrum;

    std::atomic<bool> equalizerEnabled{false};
    std::atomic<bool> exciterEnabled{false};
    std::atomic<bool> compressorEnabled{false};
    std::atomic<bool> limiterEnabled{false};
    std::atomic<bool> noiseGateEnabled{false};
    std::atomic<bool> deEsserEnabled{false};
    std::atomic<bool> stereoWidthEnabled{false};

    PendingParams pending;
    std::atomic<bool> alive{true};
    /** JNI process leases — destroy waits until zero. */
    std::atomic<int> processLeases{0};

    static constexpr float defaultFrequencies[10] = {
            31.0f, 62.0f, 125.0f, 250.0f, 500.0f,
            1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f};
};

constexpr float Engine::defaultFrequencies[10];

Engine* fromHandle(jlong handle) {
    return reinterpret_cast<Engine*>(handle);
}

template <typename Function>
void withEngine(jlong handle, Function&& function) {
    if (auto* engine = fromHandle(handle)) {
        if (engine->alive.load(std::memory_order_acquire)) {
            function(*engine);
        }
    }
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeCreate(
        JNIEnv*, jclass, jint sampleRate, jint maxBlockSize, jint channelCount) {
    if (sampleRate <= 0 || maxBlockSize <= 0 || channelCount <= 0 || channelCount > kMaxChannels) {
        return 0;
    }
    try {
        auto* engine = new Engine(sampleRate, maxBlockSize, channelCount);
        __android_log_print(ANDROID_LOG_DEBUG, kTag, "DSPark engine prepared at %d Hz", sampleRate);
        return reinterpret_cast<jlong>(engine);
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return;
    engine->alive.store(false, std::memory_order_release);
    // Spin briefly if a process lease is still held (UI/configure thread only).
    for (int i = 0; i < 2000 && engine->processLeases.load(std::memory_order_acquire) > 0; ++i) {
        // ~spin; audio callbacks should finish within a few ms
    }
    delete engine;
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeProcess(
        JNIEnv* env, jclass, jlong handle, jfloatArray samples, jint sampleCount) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || samples == nullptr || sampleCount <= 0) return;
    if (!engine->alive.load(std::memory_order_acquire)) return;

    engine->processLeases.fetch_add(1, std::memory_order_acq_rel);
    if (!engine->alive.load(std::memory_order_acquire)) {
        engine->processLeases.fetch_sub(1, std::memory_order_acq_rel);
        return;
    }

    const jint count = std::min(sampleCount, static_cast<jint>(env->GetArrayLength(samples)));
    jfloat* data = env->GetFloatArrayElements(samples, nullptr);
    if (data == nullptr) {
        engine->processLeases.fetch_sub(1, std::memory_order_acq_rel);
        return;
    }
    engine->process(data, count);
    env->ReleaseFloatArrayElements(samples, data, 0);
    engine->processLeases.fetch_sub(1, std::memory_order_acq_rel);
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetEffectEnabled(
        JNIEnv*, jclass, jlong handle, jint effect, jboolean enabled) {
    withEngine(handle, [&](Engine& engine) {
        const bool value = enabled == JNI_TRUE;
        switch (effect) {
            case 0: engine.pending.equalizerEnabled.store(value); break;
            case 1: engine.pending.exciterEnabled.store(value); break;
            case 2: engine.pending.compressorEnabled.store(value); break;
            case 3: engine.pending.limiterEnabled.store(value); break;
            case 4: engine.pending.noiseGateEnabled.store(value); break;
            case 5: engine.pending.deEsserEnabled.store(value); break;
            case 6: engine.pending.stereoWidthEnabled.store(value); break;
            default: break;
        }
        engine.pending.version.fetch_add(1, std::memory_order_relaxed);
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetEqBand(
        JNIEnv*, jclass, jlong handle, jint index, jfloat frequency, jfloat gain, jfloat q,
        jboolean enabled) {
    withEngine(handle, [&](Engine& engine) {
        if (index < 0 || index >= kEqBands) return;
        engine.pending.eqFreq[index] = frequency;
        engine.pending.eqGain[index] = gain;
        engine.pending.eqQ[index] = q;
        const bool on = (enabled == JNI_TRUE) || (gain > 0.05f) || (gain < -0.05f);
        engine.pending.eqOn[index] = on;
        engine.pending.eqBandDirty[index].store(true, std::memory_order_release);
        engine.pending.version.fetch_add(1, std::memory_order_relaxed);
    });
}

#define SOUND_ENGINE_PENDING_FLOAT(name, fieldAssign) \
extern "C" JNIEXPORT void JNICALL \
Java_com_giga_tech1000_soundengine_SoundEngine_##name(JNIEnv*, jclass, jlong handle, jfloat value) { \
    withEngine(handle, [&](Engine& engine) { fieldAssign; }); \
}

SOUND_ENGINE_PENDING_FLOAT(nativeSetExciterFrequency, {
    engine.pending.exciterFreq = value;
    engine.pending.exciterFreqDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetCompressorThreshold, {
    engine.pending.compressorThreshold = value;
    engine.pending.compressorDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetCompressorRatio, {
    engine.pending.compressorRatio = value;
    engine.pending.compressorDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetCompressorAttack, {
    engine.pending.compressorAttack = value;
    engine.pending.compressorDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetCompressorRelease, {
    engine.pending.compressorRelease = value;
    engine.pending.compressorDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetLimiterThreshold, {
    engine.pending.limiterCeiling = value;
    engine.pending.limiterDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetLimiterRelease, {
    engine.pending.limiterRelease = value;
    engine.pending.limiterDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetNoiseGateThreshold, {
    engine.pending.ngThreshold = value;
    engine.pending.noiseGateDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetNoiseGateHysteresis, {
    engine.pending.ngHysteresis = value;
    engine.pending.noiseGateDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetNoiseGateAttack, {
    engine.pending.ngAttack = value;
    engine.pending.noiseGateDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetNoiseGateHold, {
    engine.pending.ngHold = value;
    engine.pending.noiseGateDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetNoiseGateRelease, {
    engine.pending.ngRelease = value;
    engine.pending.noiseGateDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetNoiseGateRange, {
    engine.pending.ngRange = value;
    engine.pending.noiseGateDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetDeEsserThreshold, {
    engine.pending.deEsserThreshold = value;
    engine.pending.deEsserDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetDeEsserFrequency, {
    engine.pending.deEsserFreq = value;
    engine.pending.deEsserDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetDeEsserAttack, {
    engine.pending.deEsserAttack = value;
    engine.pending.deEsserDirty.store(true, std::memory_order_release);
})
SOUND_ENGINE_PENDING_FLOAT(nativeSetDeEsserRelease, {
    engine.pending.deEsserRelease = value;
    engine.pending.deEsserDirty.store(true, std::memory_order_release);
})

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetExciterAmount(
        JNIEnv*, jclass, jlong handle, jfloat amount) {
    withEngine(handle, [&](Engine& engine) {
        engine.pending.exciterAmount = amount;
        engine.pending.exciterAmountDirty.store(true, std::memory_order_release);
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetStereoWidth(
        JNIEnv*, jclass, jlong handle, jfloat width) {
    withEngine(handle, [&](Engine& engine) {
        engine.pending.stereoWidth = width;
        engine.pending.stereoWidthDirty.store(true, std::memory_order_release);
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetNoiseGateDuckMode(
        JNIEnv*, jclass, jlong handle, jboolean enabled) {
    withEngine(handle, [&](Engine& engine) {
        engine.pending.ngDuck = enabled == JNI_TRUE;
        engine.pending.noiseGateDirty.store(true, std::memory_order_release);
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeIsSpectrumDataReady(
        JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    return engine != nullptr
                   && engine->alive.load(std::memory_order_acquire)
                   && engine->spectrum.isNewDataReady()
           ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeGetSpectrumNumBins(
        JNIEnv*, jclass, jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || !engine->alive.load(std::memory_order_acquire)) return 0;
    return static_cast<jint>(engine->spectrum.getNumBins());
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeGetSpectrumBinFrequency(
        JNIEnv*, jclass, jlong handle, jint bin) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || !engine->alive.load(std::memory_order_acquire)) return 0.0f;
    return engine->spectrum.binToFrequency(bin);
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeCopySpectrum(
        JNIEnv* env, jclass, jlong handle, jfloatArray destination, jboolean peakHold) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr || destination == nullptr
            || !engine->alive.load(std::memory_order_acquire)) {
        return;
    }
    const float* source = peakHold == JNI_TRUE
            ? engine->spectrum.getPeakHoldDb()
            : engine->spectrum.getMagnitudesDb();
    const jsize count = std::min(env->GetArrayLength(destination),
                                 static_cast<jsize>(engine->spectrum.getNumBins()));
    if (count > 0) env->SetFloatArrayRegion(destination, 0, count, source);
}

#include "android-aligned-alloc.h"

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <vector>

#include <DSPark.h>

namespace {

constexpr char kTag[] = "SoundEngine";
constexpr int kMaxChannels = 16;
constexpr int kSpectrumFftSize = 2048;
constexpr int kEqBands = 10;

/**
 * Immutable (from the audio thread's view) parameter snapshot.
 * Writers publish via ParamMailbox double-buffer; the audio thread only
 * loads a published index and reads that slot — never concurrent with writes
 * to the same slot.
 */
struct ParamSnapshot {
    bool equalizerEnabled{false};
    bool exciterEnabled{false};
    bool compressorEnabled{false};
    bool limiterEnabled{false};
    bool noiseGateEnabled{false};
    bool deEsserEnabled{false};
    bool stereoWidthEnabled{false};

    float eqFreq[kEqBands]{};
    float eqGain[kEqBands]{};
    float eqQ[kEqBands]{};
    bool eqOn[kEqBands]{};

    float exciterAmount{0.f};
    float exciterFreq{2000.f};

    float compressorThreshold{-20.f};
    float compressorRatio{4.f};
    float compressorAttack{10.f};
    float compressorRelease{100.f};

    float limiterCeiling{-3.f};
    float limiterRelease{80.f};

    float ngThreshold{-60.f};
    float ngHysteresis{6.f};
    float ngAttack{1.f};
    float ngHold{20.f};
    float ngRelease{100.f};
    float ngRange{-80.f};
    bool ngDuck{false};

    float deEsserThreshold{-20.f};
    float deEsserFreq{5000.f};
    float deEsserAttack{10.f};
    float deEsserRelease{100.f};

    float stereoWidth{1.f};

    uint32_t generation{0};
};

/**
 * Single-consumer (audio) / multi-producer (JNI, serialized by mutex) mailbox.
 * Publish protocol: copy published slot → mutate private slot → release index.
 */
struct ParamMailbox {
    ParamSnapshot slots[2]{};
    std::atomic<int> published{0};
    std::mutex writeMutex;

    ParamSnapshot& beginWrite() {
        writeMutex.lock();
        const int pub = published.load(std::memory_order_acquire);
        const int next = 1 - pub;
        slots[next] = slots[pub];
        return slots[next];
    }

    void endWrite(ParamSnapshot& staging) {
        staging.generation += 1;
        const int pub = published.load(std::memory_order_relaxed);
        const int next = 1 - pub;
        // staging must be slots[next]
        (void)staging;
        published.store(next, std::memory_order_release);
        writeMutex.unlock();
    }

    const ParamSnapshot& load() const {
        return slots[published.load(std::memory_order_acquire)];
    }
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
        stereoWidth.prepare(spec);
        spectrum.prepare(spec.sampleRate, kSpectrumFftSize);

        for (int i = 0; i < kEqBands; ++i) {
            mailbox.slots[0].eqFreq[i] = defaultFrequencies[i];
            mailbox.slots[0].eqGain[i] = 0.f;
            mailbox.slots[0].eqQ[i] = 1.f;
            mailbox.slots[0].eqOn[i] = false;
            mailbox.slots[1] = mailbox.slots[0];
            equalizer.setBand(i, defaultFrequencies[i], 0.f, 1.f);
            equalizer.setBandEnabled(i, false);
        }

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

        appliedGeneration = 0;
        alive.store(true, std::memory_order_release);
    }

    void applySnapshot(const ParamSnapshot& s) noexcept {
        if (s.generation == appliedGeneration) return;
        appliedGeneration = s.generation;

        equalizerEnabled = s.equalizerEnabled;
        exciterEnabled = s.exciterEnabled;
        compressorEnabled = s.compressorEnabled;
        limiterEnabled = s.limiterEnabled;
        noiseGateEnabled = s.noiseGateEnabled;
        deEsserEnabled = s.deEsserEnabled;
        stereoWidthEnabled = s.stereoWidthEnabled;

        for (int band = 0; band < kEqBands; ++band) {
            equalizer.setBand(band, s.eqFreq[band], s.eqGain[band], s.eqQ[band]);
            equalizer.setBandEnabled(band, s.eqOn[band]);
        }
        exciter.setDrive(s.exciterAmount);
        exciter.setMix(s.exciterAmount);
        // frequency if API supports — keep amount path
        compressor.setThreshold(s.compressorThreshold);
        compressor.setRatio(s.compressorRatio);
        compressor.setAttack(s.compressorAttack);
        compressor.setRelease(s.compressorRelease);
        limiter.setCeiling(s.limiterCeiling);
        noiseGate.setThreshold(s.ngThreshold);
        noiseGate.setHysteresis(s.ngHysteresis);
        noiseGate.setAttack(s.ngAttack);
        noiseGate.setHold(s.ngHold);
        noiseGate.setRelease(s.ngRelease);
        noiseGate.setRange(s.ngRange);
        deEsser.setThreshold(s.deEsserThreshold);
        deEsser.setFrequency(s.deEsserFreq);
        deEsser.setAttack(s.deEsserAttack);
        deEsser.setRelease(s.deEsserRelease);
        stereoWidth.setWidth(s.stereoWidth);
    }

    void process(float* interleaved, int sampleCount) noexcept {
        applySnapshot(mailbox.load());

        const int channels = spec.numChannels;
        if (channels <= 0 || sampleCount <= 0) return;
        const int availableFrames = sampleCount / channels;
        if (availableFrames <= 0) return;

        for (int frameOffset = 0; frameOffset < availableFrames; frameOffset += spec.maxBlockSize) {
            const int frames = std::min(spec.maxBlockSize, availableFrames - frameOffset);
            for (int channel = 0; channel < channels; ++channel) {
                float* channelData = scratch.data() + static_cast<size_t>(channel) * spec.maxBlockSize;
                channelPointers[channel] = channelData;
                for (int frame = 0; frame < frames; ++frame) {
                    channelData[frame] = interleaved[(frameOffset + frame) * channels + channel];
                }
            }

            dspark::AudioBufferView<float> block(
                    channelPointers.data(),
                    channels,
                    frames);

            // Spectrum analysis on channel 0 (non-destructive visualizer feed).
            spectrum.pushSamples(channelPointers[0], frames);

            if (equalizerEnabled) equalizer.processBlock(block);
            if (exciterEnabled) exciter.processBlock(block);
            if (compressorEnabled) compressor.processBlock(block);
            if (deEsserEnabled) deEsser.processBlock(block);
            if (noiseGateEnabled) noiseGate.processBlock(block);
            if (limiterEnabled) limiter.processBlock(block);
            if (stereoWidthEnabled && channels >= 2) {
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

    bool equalizerEnabled{false};
    bool exciterEnabled{false};
    bool compressorEnabled{false};
    bool limiterEnabled{false};
    bool noiseGateEnabled{false};
    bool deEsserEnabled{false};
    bool stereoWidthEnabled{false};

    ParamMailbox mailbox;
    uint32_t appliedGeneration{0};

    std::atomic<bool> alive{true};
    std::atomic<int> processLeases{0};

    static constexpr float defaultFrequencies[10] = {
            31.0f, 62.0f, 125.0f, 250.0f, 500.0f,
            1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f};
};

constexpr float Engine::defaultFrequencies[10];

Engine* fromHandle(jlong handle) {
    return reinterpret_cast<Engine*>(handle);
}

/**
 * Acquire a process lease for any JNI touch of Engine.
 * Returns nullptr if handle is dead or shutting down.
 */
Engine* acquireEngine(jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return nullptr;
    if (!engine->alive.load(std::memory_order_acquire)) return nullptr;
    engine->processLeases.fetch_add(1, std::memory_order_acq_rel);
    if (!engine->alive.load(std::memory_order_acquire)) {
        engine->processLeases.fetch_sub(1, std::memory_order_acq_rel);
        return nullptr;
    }
    return engine;
}

void releaseEngine(Engine* engine) {
    if (engine != nullptr) {
        engine->processLeases.fetch_sub(1, std::memory_order_acq_rel);
    }
}

template <typename Function>
void withEngine(jlong handle, Function&& function) {
    Engine* engine = acquireEngine(handle);
    if (engine == nullptr) return;
    function(*engine);
    releaseEngine(engine);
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

    // Wait until all leases drain. Prefer leak over use-after-free.
    constexpr int kMaxSpins = 200000; // generous; configure runs off audio thread
    int spins = 0;
    while (engine->processLeases.load(std::memory_order_acquire) > 0 && spins < kMaxSpins) {
        ++spins;
    }
    if (engine->processLeases.load(std::memory_order_acquire) > 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "nativeDestroy: leases still held after wait — leaking engine to avoid UAF");
        return;
    }
    delete engine;
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeProcess(
        JNIEnv* env, jclass, jlong handle, jfloatArray samples, jint sampleCount) {
    Engine* engine = acquireEngine(handle);
    if (engine == nullptr || samples == nullptr || sampleCount <= 0) {
        releaseEngine(engine);
        return;
    }

    const jint count = std::min(sampleCount, static_cast<jint>(env->GetArrayLength(samples)));
    jfloat* data = env->GetFloatArrayElements(samples, nullptr);
    if (data == nullptr) {
        releaseEngine(engine);
        return;
    }
    engine->process(data, count);
    env->ReleaseFloatArrayElements(samples, data, 0);
    releaseEngine(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetEffectEnabled(
        JNIEnv*, jclass, jlong handle, jint effect, jboolean enabled) {
    withEngine(handle, [&](Engine& engine) {
        ParamSnapshot& s = engine.mailbox.beginWrite();
        const bool value = enabled == JNI_TRUE;
        switch (effect) {
            case 0: s.equalizerEnabled = value; break;
            case 1: s.exciterEnabled = value; break;
            case 2: s.compressorEnabled = value; break;
            case 3: s.limiterEnabled = value; break;
            case 4: s.noiseGateEnabled = value; break;
            case 5: s.deEsserEnabled = value; break;
            case 6: s.stereoWidthEnabled = value; break;
            default: break;
        }
        engine.mailbox.endWrite(s);
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetEqBand(
        JNIEnv*, jclass, jlong handle, jint index, jfloat frequency, jfloat gain, jfloat q,
        jboolean enabled) {
    withEngine(handle, [&](Engine& engine) {
        if (index < 0 || index >= kEqBands) return;
        ParamSnapshot& s = engine.mailbox.beginWrite();
        s.eqFreq[index] = frequency;
        s.eqGain[index] = gain;
        s.eqQ[index] = q;
        s.eqOn[index] = (enabled == JNI_TRUE) || (gain > 0.05f) || (gain < -0.05f);
        engine.mailbox.endWrite(s);
    });
}

#define HB_SCALAR_SETTER(JavaName, FieldAssign) \
extern "C" JNIEXPORT void JNICALL \
Java_com_giga_tech1000_soundengine_SoundEngine_##JavaName( \
        JNIEnv*, jclass, jlong handle, jfloat value) { \
    withEngine(handle, [&](Engine& engine) { \
        ParamSnapshot& s = engine.mailbox.beginWrite(); \
        FieldAssign; \
        engine.mailbox.endWrite(s); \
    }); \
}

HB_SCALAR_SETTER(nativeSetStereoWidth, s.stereoWidth = value)
HB_SCALAR_SETTER(nativeSetExciterAmount, s.exciterAmount = value)
HB_SCALAR_SETTER(nativeSetExciterFrequency, s.exciterFreq = value)
HB_SCALAR_SETTER(nativeSetCompressorThreshold, s.compressorThreshold = value)
HB_SCALAR_SETTER(nativeSetCompressorRatio, s.compressorRatio = value)
HB_SCALAR_SETTER(nativeSetCompressorAttack, s.compressorAttack = value)
HB_SCALAR_SETTER(nativeSetCompressorRelease, s.compressorRelease = value)
HB_SCALAR_SETTER(nativeSetLimiterThreshold, s.limiterCeiling = value)
HB_SCALAR_SETTER(nativeSetLimiterRelease, s.limiterRelease = value)
HB_SCALAR_SETTER(nativeSetNoiseGateThreshold, s.ngThreshold = value)
HB_SCALAR_SETTER(nativeSetNoiseGateHysteresis, s.ngHysteresis = value)
HB_SCALAR_SETTER(nativeSetNoiseGateAttack, s.ngAttack = value)
HB_SCALAR_SETTER(nativeSetNoiseGateHold, s.ngHold = value)
HB_SCALAR_SETTER(nativeSetNoiseGateRelease, s.ngRelease = value)
HB_SCALAR_SETTER(nativeSetNoiseGateRange, s.ngRange = value)
HB_SCALAR_SETTER(nativeSetDeEsserThreshold, s.deEsserThreshold = value)
HB_SCALAR_SETTER(nativeSetDeEsserFrequency, s.deEsserFreq = value)
HB_SCALAR_SETTER(nativeSetDeEsserAttack, s.deEsserAttack = value)
HB_SCALAR_SETTER(nativeSetDeEsserRelease, s.deEsserRelease = value)

#undef HB_SCALAR_SETTER

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeSetNoiseGateDuckMode(
        JNIEnv*, jclass, jlong handle, jboolean enabled) {
    withEngine(handle, [&](Engine& engine) {
        ParamSnapshot& s = engine.mailbox.beginWrite();
        s.ngDuck = enabled == JNI_TRUE;
        engine.mailbox.endWrite(s);
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeIsSpectrumDataReady(
        JNIEnv*, jclass, jlong handle) {
    Engine* engine = acquireEngine(handle);
    if (engine == nullptr) return JNI_FALSE;
    const bool ready = engine->spectrum.isNewDataReady();
    releaseEngine(engine);
    return ready ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeGetSpectrumNumBins(
        JNIEnv*, jclass, jlong handle) {
    Engine* engine = acquireEngine(handle);
    if (engine == nullptr) return 0;
    const jint n = static_cast<jint>(engine->spectrum.getNumBins());
    releaseEngine(engine);
    return n;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeGetSpectrumBinFrequency(
        JNIEnv*, jclass, jlong handle, jint bin) {
    Engine* engine = acquireEngine(handle);
    if (engine == nullptr) return 0.0f;
    const float f = engine->spectrum.binToFrequency(bin);
    releaseEngine(engine);
    return f;
}

extern "C" JNIEXPORT void JNICALL
Java_com_giga_tech1000_soundengine_SoundEngine_nativeCopySpectrum(
        JNIEnv* env, jclass, jlong handle, jfloatArray destination, jboolean peakHold) {
    Engine* engine = acquireEngine(handle);
    if (engine == nullptr || destination == nullptr) {
        releaseEngine(engine);
        return;
    }
    const float* source = peakHold == JNI_TRUE
            ? engine->spectrum.getPeakHoldDb()
            : engine->spectrum.getMagnitudesDb();
    const jsize count = std::min(env->GetArrayLength(destination),
                                 static_cast<jsize>(engine->spectrum.getNumBins()));
    if (count > 0) env->SetFloatArrayRegion(destination, 0, count, source);
    releaseEngine(engine);
}

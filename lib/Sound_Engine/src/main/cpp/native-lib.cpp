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
 * Writers publish via ParamMailbox triple-buffer; the audio thread pins a
 * published slot so writers never mutate the snapshot under the reader.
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
 * Triple-buffer snapshot mailbox (single audio consumer, serialized JNI writers).
 *
 * Invariants:
 * - Audio thread never takes writeMutex and never allocates.
 * - Writer never mutates the slot currently pinned by the reader (readerSlot),
 *   nor the currently published slot (copies from published into a free third slot).
 * - Publication is a single atomic store of the new index (release).
 * - If updates arrive faster than the audio thread consumes them, intermediate
 *   snapshots may be skipped; the latest published generation remains visible.
 */
struct ParamMailbox {
    static constexpr int kSlots = 3;

    ParamSnapshot slots[kSlots]{};
    std::atomic<int> published{0};
    /** Slot index the audio thread is reading; -1 when not pinned. */
    std::atomic<int> readerSlot{-1};
    int writeSlot{0};
    std::mutex writeMutex;

    ParamSnapshot& beginWrite() {
        writeMutex.lock();
        const int pub = published.load(std::memory_order_acquire);
        const int busy = readerSlot.load(std::memory_order_acquire);
        int next = -1;
        for (int i = 0; i < kSlots; ++i) {
            if (i != pub && i != busy) {
                next = i;
                break;
            }
        }
        if (next < 0) {
            // Three slots always yield a free index when busy is -1 or equals pub;
            // defensive fallback: prefer non-published.
            next = (pub + 1) % kSlots;
            if (next == busy) {
                next = (pub + 2) % kSlots;
            }
        }
        slots[next] = slots[pub];
        writeSlot = next;
        return slots[next];
    }

    void endWrite(ParamSnapshot& staging) {
        staging.generation += 1;
        published.store(writeSlot, std::memory_order_release);
        writeMutex.unlock();
    }

    /**
     * Pin published slot for the duration of process(). Writer will not recycle
     * this index until unpin(). No mutex on the audio path.
     */
    const ParamSnapshot& pinAndLoad() {
        int idx = published.load(std::memory_order_acquire);
        readerSlot.store(idx, std::memory_order_release);
        // Prefer the newest published snapshot after the pin is visible to writers.
        const int newest = published.load(std::memory_order_acquire);
        if (newest != idx) {
            readerSlot.store(newest, std::memory_order_release);
            idx = newest;
        }
        return slots[idx];
    }

    void unpin() {
        readerSlot.store(-1, std::memory_order_release);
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
            mailbox.slots[2] = mailbox.slots[0];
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
        leaseState.store(0, std::memory_order_release);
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
        if (interleaved == nullptr || sampleCount <= 0) {
            return;
        }
        const ParamSnapshot& snap = mailbox.pinAndLoad();
        applySnapshot(snap);

        const int channels = spec.numChannels;
        if (channels <= 0) {
            mailbox.unpin();
            return;
        }
        const int availableFrames = sampleCount / channels;
        if (availableFrames <= 0) {
            mailbox.unpin();
            return;
        }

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
        mailbox.unpin();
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

    /**
     * Bit 31 = shutting down (no new leases).
     * Bits 0..30 = outstanding JNI/audio leases.
     * tryAcquire never observes a deleted Engine: destroy waits for zero leases
     * after setting the shutdown bit, then deletes.
     */
    std::atomic<uint32_t> leaseState{0};

    static constexpr float defaultFrequencies[10] = {
            31.0f, 62.0f, 125.0f, 250.0f, 500.0f,
            1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f};
};

constexpr float Engine::defaultFrequencies[10];

Engine* fromHandle(jlong handle) {
    return reinterpret_cast<Engine*>(handle);
}

constexpr uint32_t kLeaseShutdownBit = 0x80000000u;
constexpr uint32_t kLeaseCountMask = 0x7fffffffu;

bool tryAcquireLease(Engine* engine) {
    uint32_t cur = engine->leaseState.load(std::memory_order_acquire);
    for (;;) {
        if ((cur & kLeaseShutdownBit) != 0) {
            return false;
        }
        const uint32_t next = cur + 1u;
        if (engine->leaseState.compare_exchange_weak(
                cur, next, std::memory_order_acq_rel, std::memory_order_acquire)) {
            return true;
        }
    }
}

void releaseLease(Engine* engine) {
    if (engine != nullptr) {
        engine->leaseState.fetch_sub(1u, std::memory_order_acq_rel);
    }
}

/**
 * Acquire a lease for any JNI/audio touch of Engine.
 * Safe against concurrent nativeDestroy: shutdown bit is set before delete,
 * and tryAcquire fails once shutdown is visible. The pointer remains valid
 * until all leases drain.
 */
Engine* acquireEngine(jlong handle) {
    auto* engine = fromHandle(handle);
    if (engine == nullptr) return nullptr;
    if (!tryAcquireLease(engine)) return nullptr;
    return engine;
}

void releaseEngine(Engine* engine) {
    releaseLease(engine);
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

    // Publish shutdown: no new leases. Must run off the audio thread.
    uint32_t cur = engine->leaseState.load(std::memory_order_acquire);
    for (;;) {
        const uint32_t next = cur | kLeaseShutdownBit;
        if (engine->leaseState.compare_exchange_weak(
                cur, next, std::memory_order_acq_rel, std::memory_order_acquire)) {
            break;
        }
    }

    constexpr int kMaxSpins = 2000000;
    int spins = 0;
    while ((engine->leaseState.load(std::memory_order_acquire) & kLeaseCountMask) != 0
           && spins < kMaxSpins) {
        ++spins;
    }
    if ((engine->leaseState.load(std::memory_order_acquire) & kLeaseCountMask) != 0) {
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

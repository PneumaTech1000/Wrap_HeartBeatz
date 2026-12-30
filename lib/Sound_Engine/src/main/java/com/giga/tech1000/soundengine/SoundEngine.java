package com.giga.tech1000.soundengine;

import androidx.annotation.NonNull;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Native DSPark host and real-time effect chain.
 * <p>
 * Lifetime protocol (Phase 1.2): every JNI entry takes a Java operation lease
 * via {@link #enter()} / {@link #leave()} so {@link #close()} can wait for
 * in-flight setters, spectrum reads, and process callbacks before
 * {@code nativeDestroy}. Native code adds a second lease layer with a shutdown bit.
 */
public final class SoundEngine implements AutoCloseable {

    static {
        System.loadLibrary("sound_engine");
    }

    private volatile long nativeHandle;
    private final int sampleRate;
    private final int maxBlockSize;
    private final int channelCount;

    /** True after {@link #close()} begins; new enter() fails. */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * In-flight Java operations (process, setters, getters, spectrum).
     * close() waits until this is zero before destroying native memory.
     */
    private final AtomicInteger opDepth = new AtomicInteger(0);

    public SoundEngine(int sampleRate, int maxBlockSize, int channelCount) {
        if (sampleRate <= 0 || maxBlockSize <= 0 || channelCount <= 0) {
            throw new IllegalArgumentException("Audio format values must be positive");
        }
        this.sampleRate = sampleRate;
        this.maxBlockSize = maxBlockSize;
        this.channelCount = channelCount;
        nativeHandle = nativeCreate(sampleRate, maxBlockSize, channelCount);
        if (nativeHandle == 0) {
            throw new IllegalStateException("Unable to create native DSPark engine");
        }
    }

    public int getSampleRate() {
        return sampleRate;
    }

    public int getMaxBlockSize() {
        return maxBlockSize;
    }

    public int getChannelCount() {
        return channelCount;
    }

    public boolean isReleased() {
        return closed.get() || nativeHandle == 0;
    }

    /**
     * Begin a JNI-backed operation. Returns 0 if closed or handle is gone.
     * Always pair with {@link #leave()} in a finally block when non-zero was used
     * (leave is safe even when enter returned 0 if you always leave after enter).
     */
    private long enter() {
        opDepth.incrementAndGet();
        if (closed.get()) {
            opDepth.decrementAndGet();
            return 0L;
        }
        long handle = nativeHandle;
        if (handle == 0L) {
            opDepth.decrementAndGet();
            return 0L;
        }
        return handle;
    }

    private void leave() {
        opDepth.decrementAndGet();
    }

    public void process(@NonNull float[] samples) {
        process(samples, samples.length);
    }

    /**
     * Real-time entry: no-op if released. Never throws after release so Media3
     * callbacks cannot crash the pipeline during engine swap.
     */
    public void process(@NonNull float[] samples, int sampleCount) {
        if (sampleCount <= 0) return;
        if (sampleCount > samples.length) {
            throw new IllegalArgumentException("sampleCount exceeds sample array length");
        }
        long handle = enter();
        if (handle == 0L) return;
        try {
            nativeProcess(handle, samples, sampleCount);
        } finally {
            leave();
        }
    }

    private long requireHandle() {
        long handle = enter();
        if (handle == 0L) {
            throw new IllegalStateException("SoundEngine is closed");
        }
        return handle;
    }

    /** Setter path: enter once, native call, leave. No-op if already closed. */
    private void withHandle(HandleConsumer consumer) {
        long handle = enter();
        if (handle == 0L) return;
        try {
            consumer.accept(handle);
        } finally {
            leave();
        }
    }

    @FunctionalInterface
    private interface HandleConsumer {
        void accept(long handle);
    }

    public void setEqualizerEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 0, enabled));
    }

    public void setEqualizerBand(int index, float frequency, float gainDb, float q, boolean enabled) {
        withHandle(h -> nativeSetEqBand(h, index, frequency, gainDb, q, enabled));
    }

    public void setStereoWideningEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 6, enabled));
    }

    public void setStereoWideningWidth(float width) {
        withHandle(h -> nativeSetStereoWidth(h, width));
    }

    public void setExciterEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 1, enabled));
    }

    public void setExciterAmount(float amount) {
        withHandle(h -> nativeSetExciterAmount(h, amount));
    }

    public void setExciterFrequency(float frequency) {
        withHandle(h -> nativeSetExciterFrequency(h, frequency));
    }

    public void setCompressorEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 2, enabled));
    }

    public void setCompressorThreshold(float threshold) {
        withHandle(h -> nativeSetCompressorThreshold(h, threshold));
    }

    public void setCompressorRatio(float ratio) {
        withHandle(h -> nativeSetCompressorRatio(h, ratio));
    }

    public void setCompressorAttack(float attack) {
        withHandle(h -> nativeSetCompressorAttack(h, attack));
    }

    public void setCompressorRelease(float release) {
        withHandle(h -> nativeSetCompressorRelease(h, release));
    }

    public void setLimiterEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 3, enabled));
    }

    public void setLimiterThreshold(float threshold) {
        withHandle(h -> nativeSetLimiterThreshold(h, threshold));
    }

    public void setLimiterRelease(float release) {
        withHandle(h -> nativeSetLimiterRelease(h, release));
    }

    public void setNoiseGateEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 4, enabled));
    }

    public void setNoiseGateThreshold(float threshold) {
        withHandle(h -> nativeSetNoiseGateThreshold(h, threshold));
    }

    public void setNoiseGateHysteresis(float hysteresis) {
        withHandle(h -> nativeSetNoiseGateHysteresis(h, hysteresis));
    }

    public void setNoiseGateAttack(float attack) {
        withHandle(h -> nativeSetNoiseGateAttack(h, attack));
    }

    public void setNoiseGateHold(float hold) {
        withHandle(h -> nativeSetNoiseGateHold(h, hold));
    }

    public void setNoiseGateRelease(float release) {
        withHandle(h -> nativeSetNoiseGateRelease(h, release));
    }

    public void setNoiseGateRange(float range) {
        withHandle(h -> nativeSetNoiseGateRange(h, range));
    }

    public void setNoiseGateDuckMode(boolean enabled) {
        withHandle(h -> nativeSetNoiseGateDuckMode(h, enabled));
    }

    public void setDeEsserEnabled(boolean enabled) {
        withHandle(h -> nativeSetEffectEnabled(h, 5, enabled));
    }

    public void setDeEsserThreshold(float threshold) {
        withHandle(h -> nativeSetDeEsserThreshold(h, threshold));
    }

    public void setDeEsserFrequency(float frequency) {
        withHandle(h -> nativeSetDeEsserFrequency(h, frequency));
    }

    public void setDeEsserAttack(float attack) {
        withHandle(h -> nativeSetDeEsserAttack(h, attack));
    }

    public void setDeEsserRelease(float release) {
        withHandle(h -> nativeSetDeEsserRelease(h, release));
    }

    public boolean isSpectrumDataReady() {
        long handle = enter();
        if (handle == 0L) return false;
        try {
            return nativeIsSpectrumDataReady(handle);
        } finally {
            leave();
        }
    }

    public int getSpectrumNumBins() {
        long handle = enter();
        if (handle == 0L) return 0;
        try {
            return nativeGetSpectrumNumBins(handle);
        } finally {
            leave();
        }
    }

    public float getSpectrumBinFrequency(int binIndex) {
        long handle = enter();
        if (handle == 0L) return 0f;
        try {
            return nativeGetSpectrumBinFrequency(handle, binIndex);
        } finally {
            leave();
        }
    }

    public void copySpectrum(@NonNull float[] destination, boolean peakHold) {
        long handle = enter();
        if (handle == 0L) return;
        try {
            nativeCopySpectrum(handle, destination, peakHold);
        } finally {
            leave();
        }
    }

    /** Live spectrum magnitudes in dB (same bins as {@link #getSpectrumNumBins()}). */
    public void getSpectrumMagnitudes(@NonNull float[] destination) {
        copySpectrum(destination, false);
    }

    /** Peak-hold spectrum magnitudes in dB. */
    public void getSpectrumPeakHold(@NonNull float[] destination) {
        copySpectrum(destination, true);
    }

    /**
     * Closes the engine. Waits for in-flight Java operations, then destroys native
     * state on this thread (must not be the audio thread). Safe to call twice.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        // Wait until every enter() has left (including concurrent process).
        final long deadline = System.nanoTime() + 2_000_000_000L; // 2s
        while (opDepth.get() > 0 && System.nanoTime() < deadline) {
            Thread.yield();
        }
        if (opDepth.get() > 0) {
            android.util.Log.e("SoundEngine", "close: opDepth still " + opDepth.get()
                    + " after wait — proceeding to nativeDestroy");
        }
        long handle = nativeHandle;
        nativeHandle = 0L;
        if (handle != 0L) {
            nativeDestroy(handle);
        }
    }

    private static native long nativeCreate(int sampleRate, int maxBlockSize, int channelCount);

    private static native void nativeDestroy(long handle);

    private static native void nativeProcess(long handle, float[] samples, int sampleCount);

    private static native void nativeSetEffectEnabled(long handle, int effect, boolean enabled);

    private static native void nativeSetEqBand(
            long handle, int index, float frequency, float gainDb, float q, boolean enabled);

    private static native void nativeSetStereoWidth(long handle, float width);

    private static native void nativeSetExciterAmount(long handle, float amount);

    private static native void nativeSetExciterFrequency(long handle, float frequency);

    private static native void nativeSetCompressorThreshold(long handle, float threshold);

    private static native void nativeSetCompressorRatio(long handle, float ratio);

    private static native void nativeSetCompressorAttack(long handle, float attack);

    private static native void nativeSetCompressorRelease(long handle, float release);

    private static native void nativeSetLimiterThreshold(long handle, float threshold);

    private static native void nativeSetLimiterRelease(long handle, float release);

    private static native void nativeSetNoiseGateThreshold(long handle, float threshold);

    private static native void nativeSetNoiseGateHysteresis(long handle, float hysteresis);

    private static native void nativeSetNoiseGateAttack(long handle, float attack);

    private static native void nativeSetNoiseGateHold(long handle, float hold);

    private static native void nativeSetNoiseGateRelease(long handle, float release);

    private static native void nativeSetNoiseGateRange(long handle, float range);

    private static native void nativeSetNoiseGateDuckMode(long handle, boolean enabled);

    private static native void nativeSetDeEsserThreshold(long handle, float threshold);

    private static native void nativeSetDeEsserFrequency(long handle, float frequency);

    private static native void nativeSetDeEsserAttack(long handle, float attack);

    private static native void nativeSetDeEsserRelease(long handle, float release);

    private static native boolean nativeIsSpectrumDataReady(long handle);

    private static native int nativeGetSpectrumNumBins(long handle);

    private static native float nativeGetSpectrumBinFrequency(long handle, int binIndex);

    private static native void nativeCopySpectrum(long handle, float[] destination, boolean peakHold);
}

package com.giga.tech1000.soundengine;

import android.util.Log;

import androidx.annotation.Nullable;

/**
 * Process-wide owner for the native DSPark engine.
 * <p>
 * Media3 {@code DspAudioProcessor} is sample-rate authority via {@link #configure}.
 * UI uses {@link #getCurrent()} and never forces a rate that would wipe the live engine
 * without re-applying state — see {@link #setOnEngineRecreated}.
 * <p>
 * <b>Lifetime:</b> {@link #configure} unpublishes the old engine before {@link SoundEngine#close()},
 * so audio callbacks cannot obtain a pointer that is being destroyed.
 */
public final class SoundEngineHolder {

    private static final String TAG = "SoundEngineHolder";

    private static SoundEngine instance;
    private static int sampleRate;
    private static int maxBlockSize;
    private static int channelCount;
    @Nullable private static volatile Runnable onEngineRecreated;
    private static int generation;

    private SoundEngineHolder() {}

    public static synchronized void setOnEngineRecreated(@Nullable Runnable callback) {
        onEngineRecreated = callback;
    }

    /** Monotonic id bumped on each successful configure that creates a new engine. */
    public static synchronized int getGeneration() {
        return generation;
    }

    @Nullable
    public static synchronized SoundEngine getCurrent() {
        if (instance == null) {
            return configure(48000, 4096, 2);
        }
        return instance;
    }

    public static synchronized SoundEngine getInstance(int sampleRate, int maxBlockSize, int channelCount) {
        return configure(sampleRate, maxBlockSize, channelCount);
    }

    public static synchronized SoundEngine configure(int sampleRate, int maxBlockSize, int channelCount) {
        if (sampleRate <= 0 || maxBlockSize <= 0 || channelCount <= 0) {
            throw new IllegalArgumentException("Audio format values must be positive");
        }
        if (instance != null
                && SoundEngineHolder.sampleRate == sampleRate
                && SoundEngineHolder.maxBlockSize == maxBlockSize
                && SoundEngineHolder.channelCount == channelCount) {
            return instance;
        }
        boolean wasLive = instance != null;
        SoundEngine previous = instance;
        // Unpublish first — concurrent getCurrent/process must not use retiring engine
        instance = null;
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception e) {
                Log.w(TAG, "previous engine close failed", e);
            }
        }
        instance = new SoundEngine(sampleRate, maxBlockSize, channelCount);
        SoundEngineHolder.sampleRate = sampleRate;
        SoundEngineHolder.maxBlockSize = maxBlockSize;
        SoundEngineHolder.channelCount = channelCount;
        generation++;
        if (wasLive) {
            Runnable cb = onEngineRecreated;
            if (cb != null) {
                try {
                    cb.run();
                } catch (Exception e) {
                    Log.w(TAG, "onEngineRecreated failed", e);
                }
            }
        }
        return instance;
    }

    public static synchronized int getSampleRate() {
        return sampleRate;
    }

    public static synchronized boolean isReady() {
        return instance != null && !instance.isReleased();
    }

    public static synchronized void release() {
        SoundEngine previous = instance;
        instance = null;
        sampleRate = 0;
        maxBlockSize = 0;
        channelCount = 0;
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception e) {
                Log.w(TAG, "release close failed", e);
            }
        }
    }
}

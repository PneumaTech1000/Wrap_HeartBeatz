package com.giga.tech1000.soundengine;

import androidx.annotation.Nullable;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Publishes the live {@link SoundEngine} for the audio path without blocking it.
 * <p>
 * {@link #getCurrent()} is wait-free (atomic read) and never creates an engine.
 * Format changes run on the control plane via {@link #configure}; the previous
 * engine is unpublished before {@link SoundEngine#close()}.
 * <p>
 * When a new native engine is created, {@link #setOnEngineRecreated(Runnable)}
 * runs so parameter owners (e.g. {@code AudioEngine}) can reapply DSP state.
 */
public final class SoundEngineHolder {

    private static final AtomicReference<SoundEngine> CURRENT = new AtomicReference<>(null);
    private static final AtomicInteger GENERATION = new AtomicInteger(0);
    private static final Object CONFIG_LOCK = new Object();

    @Nullable
    private static volatile Runnable onEngineRecreated;

    private SoundEngineHolder() {}

    @Nullable
    public static SoundEngine getCurrent() {
        return CURRENT.get();
    }

    public static int generation() {
        return GENERATION.get();
    }

    public static void setOnEngineRecreated(@Nullable Runnable listener) {
        onEngineRecreated = listener;
    }

    public static SoundEngine configure(int sampleRate, int maxBlockSize, int channelCount) {
        synchronized (CONFIG_LOCK) {
            SoundEngine existing = CURRENT.get();
            if (existing != null
                    && existing.getSampleRate() == sampleRate
                    && existing.getChannelCount() == channelCount
                    && existing.getMaxBlockSize() >= maxBlockSize) {
                return existing;
            }

            SoundEngine created = new SoundEngine(sampleRate, maxBlockSize, channelCount);
            SoundEngine previous = CURRENT.getAndSet(created);
            GENERATION.incrementAndGet();
            if (previous != null && previous != created) {
                previous.close();
            }

            Runnable listener = onEngineRecreated;
            if (listener != null) {
                try {
                    listener.run();
                } catch (RuntimeException e) {
                    android.util.Log.e("SoundEngineHolder", "onEngineRecreated failed", e);
                }
            }
            return created;
        }
    }

    public static void release() {
        synchronized (CONFIG_LOCK) {
            SoundEngine previous = CURRENT.getAndSet(null);
            if (previous != null) {
                previous.close();
            }
        }
    }
}

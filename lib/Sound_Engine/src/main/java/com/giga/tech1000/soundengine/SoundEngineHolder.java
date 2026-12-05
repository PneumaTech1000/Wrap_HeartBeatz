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
 */
public final class SoundEngineHolder {

    private static final AtomicReference<SoundEngine> CURRENT = new AtomicReference<>(null);
    private static final AtomicInteger GENERATION = new AtomicInteger(0);
    private static final Object CONFIG_LOCK = new Object();

    private SoundEngineHolder() {}

    /**
     * Non-blocking read for the audio callback. May return null if not configured yet.
     */
    @Nullable
    public static SoundEngine getCurrent() {
        return CURRENT.get();
    }

    public static int generation() {
        return GENERATION.get();
    }

    /**
     * Control-plane only. Never call from the audio callback.
     */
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

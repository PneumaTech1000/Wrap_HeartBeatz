package com.giga.tech1000.heartbeatz.architecture.audio;

import android.util.Log;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;

import androidx.annotation.Nullable;

import com.giga.tech1000.heartbeatz.utils.Preset;
import com.giga.tech1000.heartbeatz.utils.audio.ParametricEQBand;
import com.giga.tech1000.media_player.engine.AudioEngine;

import java.util.List;

/**
 * Applies equalizer + core effect state to {@link AudioEngine}.
 * Extracted from EqualizerViewModel so the ViewModel owns LiveData, not DSP push details.
 */
public final class EqDspApplicator {

    private static final String TAG = "EqDspApplicator";

    private EqDspApplicator() {}

    public static void applyEqualizerBands(
            @Nullable AudioEngine engine,
            boolean enabled,
            @Nullable List<ParametricEQBand> bands) {
        if (engine == null) return;
        DomainThreads.assertMain("EqDspApplicator.applyEqualizerBands");
        try {
            engine.enableEqualizer(enabled);
            if (bands == null || bands.isEmpty()) return;
            int n = Math.min(bands.size(), engine.getNumberOfBands());
            for (int i = 0; i < n; i++) {
                ParametricEQBand b = bands.get(i);
                if (b == null) continue;
                engine.setParametricEqualizerBand(
                        i,
                        b.getFrequencyHz(),
                        b.getGainDb(),
                        b.getQFactor(),
                        enabled && b.getGainDb() != 0f);
            }
        } catch (Exception e) {
            Log.w(TAG, "applyEqualizerBands failed", e);
        }
    }

    public static void applyPreset(
            @Nullable AudioEngine engine,
            @Nullable Preset preset,
            boolean equalizerEnabled) {
        if (engine == null || preset == null) return;
        try {
            applyEqualizerBands(engine, equalizerEnabled, preset.getEqBands());
        } catch (Exception e) {
            Log.w(TAG, "applyPreset failed", e);
        }
    }

    public static void applyBass(@Nullable AudioEngine engine, boolean enabled, int strength) {
        if (engine == null) return;
        try {
            if (enabled) {
                engine.setBassBoost(strength);
            } else {
                engine.setBassBoost(0);
            }
        } catch (Exception e) {
            Log.w(TAG, "bass failed", e);
        }
    }

    public static void applyVirtualizer(@Nullable AudioEngine engine, boolean enabled, int strength) {
        if (engine == null) return;
        try {
            engine.setVirtualizer(enabled ? strength : 0);
        } catch (Exception e) {
            Log.w(TAG, "virtualizer failed", e);
        }
    }

    public static void applyLoudness(@Nullable AudioEngine engine, boolean enabled, int gainMb) {
        if (engine == null) return;
        try {
            engine.setLoudnessGain(enabled ? gainMb : 0);
        } catch (Exception e) {
            Log.w(TAG, "loudness failed", e);
        }
    }

    public static void applyLimiter(@Nullable AudioEngine engine, boolean enabled, float thresholdDb) {
        if (engine == null) return;
        try {
            engine.setLimiterEnabled(enabled);
            if (enabled) {
                engine.setLimiterThreshold(thresholdDb);
            }
        } catch (Exception e) {
            Log.w(TAG, "limiter failed", e);
        }
    }

    /**
     * Re-push full preset + core effects after session / route change.
     */
    public static void reapplyAll(
            @Nullable AudioEngine engine,
            @Nullable Preset preset,
            boolean eqOn,
            boolean bassOn,
            int bassStrength,
            boolean virtOn,
            int virtStrength,
            boolean loudOn,
            int loudGain,
            boolean limiterOn,
            float limiterThresh) {
        if (engine == null) return;
        applyPreset(engine, preset, eqOn);
        applyBass(engine, bassOn, bassStrength);
        applyVirtualizer(engine, virtOn, virtStrength);
        applyLoudness(engine, loudOn, loudGain);
        applyLimiter(engine, limiterOn, limiterThresh);
    }

    /**
     * Full preset → AudioEngine (EQ bands + all effect modules).
     */
    public static void applyFullPreset(@Nullable AudioEngine engine, @Nullable Preset preset) {
        if (engine == null || preset == null) return;
        try {
            applyEqualizerBands(engine, true, preset.getEqBands());

            engine.enableBass(preset.isBassEnabled());
            engine.setBassBoost(preset.isBassEnabled() ? (short) preset.getBassStrength() : (short) 0);

            engine.enableVirtualizer(preset.isVirtualizerEnabled());
            engine.setVirtualizer(preset.isVirtualizerEnabled()
                    ? (short) preset.getVirtualizerStrength() : (short) 0);

            engine.enableLoudness(preset.isLoudnessEnabled());
            engine.setLoudnessGain(preset.isLoudnessEnabled() ? preset.getLoudnessGain() : 0);

            engine.setReverbEnabled(preset.isReverbEnabled());
            if (preset.isReverbEnabled()) {
                engine.setReverbProperties(preset.getReverbRoomLevel(), preset.getReverbDecayTime());
            }

            engine.setStereoWideningEnabled(preset.isStereoWideningEnabled());
            engine.setStereoWideningWidth(preset.getStereoWideningWidth());

            engine.setExciterEnabled(preset.isExciterEnabled());
            engine.setExciterAmount(preset.getExciterAmount());
            engine.setExciterFrequency(preset.getExciterFrequency());

            engine.setCompressorEnabled(preset.isCompressorEnabled());
            engine.setCompressorThreshold(preset.getCompressorThreshold());
            engine.setCompressorRatio(preset.getCompressorRatio());
            engine.setCompressorAttack(preset.getCompressorAttack());
            engine.setCompressorRelease(preset.getCompressorRelease());

            engine.setLimiterEnabled(preset.isLimiterEnabled());
            engine.setLimiterThreshold(preset.getLimiterThreshold());

            engine.setNoiseGateEnabled(preset.isNoiseGateEnabled());
            engine.setNoiseGateThreshold(preset.getNoiseGateThreshold());

            engine.setDeEsserEnabled(preset.isDeEsserEnabled());
            engine.setDeEsserThreshold(preset.getDeEsserThreshold());
            engine.setDeEsserFrequency(preset.getDeEsserFrequency());
        } catch (Exception e) {
            Log.w(TAG, "applyFullPreset failed", e);
        }
    }
}

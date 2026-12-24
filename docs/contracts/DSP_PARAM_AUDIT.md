# DSP parameter audit (Phase 5.5)

All UI-exposed effect controls must either reach native DSPark via `SoundEngine` / `EqDspApplicator`, or be removed from the UI.

## Applied in native (`SoundEngine` → `native-lib.cpp` ParamMailbox)

| Control | JNI / mailbox |
|---------|----------------|
| EQ enable + 10 bands (freq, gain, Q, on) | `nativeSetEffectEnabled(0)`, `nativeSetEqBand` |
| Exciter enable / amount / frequency | effect `1`, amount, frequency |
| Compressor enable / threshold / ratio / attack / release | effect `2` + setters |
| Limiter enable / threshold / release | effect `3` + setters |
| Noise gate enable / threshold / hysteresis / attack / hold / release / range / duck | effect `4` + setters |
| De-esser enable / threshold / frequency / attack / release | effect `5` + setters |
| Stereo width enable / width | effect `6`, `nativeSetStereoWidth` |
| Spectrum bins | `nativeCopySpectrum` / bin helpers |

## Application path

`EqualizerViewModel` / `EqDspApplicator` → `AudioEngine` → `SoundEngineHolder` → `SoundEngine` setters → triple-buffer mailbox → `process()`.

## Not product UI (must not appear as user knobs unless wired)

- Android `AudioEffect` / OpenSL system EQ — **forbidden** (project policy).
- Client-side “bass/virtualizer strength” on `SettingEntity` if not pushed to DSPark — treat as **legacy storage only**; prefer EQ bands + exciter in the equalizer panel.

## Honesty rule

If a control cannot be applied on the audio thread within one process cycle after publish, do not expose it in Settings or EQ UI.

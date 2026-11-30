package com.giga.tech1000.heartbeatz.architecture.party;

import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

/**
 * Central sink for party/sync failures.
 * <p>
 * Call {@link #report} instead of empty {@code catch}. Soft failures still log;
 * hard failures update {@link #latestFailure()} for UI observers.
 * <p>
 * Process-wide singleton so TimeEnginePlayerBridge and media lifecycle can report
 * without holding PartyLiveBridge.
 */
public final class PartyFailureReporter {

    private static final PartyFailureReporter INSTANCE = new PartyFailureReporter();

    private final MutableLiveData<PartyFailure> latest = new MutableLiveData<>();
    private final MutableLiveData<PartyFailure> latestHard = new MutableLiveData<>();

    private PartyFailureReporter() {}

    @NonNull
    public static PartyFailureReporter get() {
        return INSTANCE;
    }

    @NonNull
    public LiveData<PartyFailure> latestFailure() {
        return latest;
    }

    /** Only non-soft events (suitable for toast / banner). */
    @NonNull
    public LiveData<PartyFailure> latestHardFailure() {
        return latestHard;
    }

    public void clear() {
        latest.postValue(null);
        latestHard.postValue(null);
    }

    /**
     * Log + publish a failure. Always logs; hard events also post to hard LiveData.
     */
    public void report(
            @NonNull PartyFailureCode code,
            @NonNull String component,
            @NonNull String message,
            @Nullable Throwable t,
            boolean soft) {
        String detail = null;
        if (t != null) {
            detail = t.getClass().getSimpleName() + ": " + safeMsg(t);
        }
        PartyFailure f = new PartyFailure(
                SystemClock.elapsedRealtime(),
                code,
                component,
                message,
                detail,
                soft);
        latest.postValue(f);
        if (!soft) {
            latestHard.postValue(f);
        }
        if (soft) {
            PartyLog.w(component, message + (detail != null ? " — " + detail : ""), t);
        } else {
            PartyLog.e(component, message + (detail != null ? " — " + detail : ""), t);
        }
    }

    public void soft(
            @NonNull PartyFailureCode code,
            @NonNull String component,
            @NonNull String message,
            @Nullable Throwable t) {
        report(code, component, message, t, true);
    }

    public void hard(
            @NonNull PartyFailureCode code,
            @NonNull String component,
            @NonNull String message,
            @Nullable Throwable t) {
        report(code, component, message, t, false);
    }

    /**
     * Run an action; on any Exception soft-report and return {@code fallback}.
     */
    public <T> T softCall(
            @NonNull PartyFailureCode code,
            @NonNull String component,
            @NonNull String op,
            @NonNull CallableX<T> body,
            @Nullable T fallback) {
        try {
            return body.call();
        } catch (Exception e) {
            soft(code, component, op + " failed", e);
            return fallback;
        }
    }

    /**
     * Run an action; on failure hard-report (default for publish/upload).
     */
    public void hardRun(
            @NonNull PartyFailureCode code,
            @NonNull String component,
            @NonNull String op,
            @NonNull RunnableX body) {
        try {
            body.run();
        } catch (Exception e) {
            hard(code, component, op + " failed", e);
        }
    }

    @NonNull
    private static String safeMsg(@NonNull Throwable t) {
        String m = t.getMessage();
        return m != null ? m : t.toString();
    }

    @FunctionalInterface
    public interface CallableX<T> {
        T call() throws Exception;
    }

    @FunctionalInterface
    public interface RunnableX {
        void run() throws Exception;
    }
}

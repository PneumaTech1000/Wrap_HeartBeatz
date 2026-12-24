package com.giga.tech1000.heartbeatz.architecture;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Process-wide domain threading policy for party / playback / media.
 * See {@code THREADING.md}.
 * <p>
 * <b>Main:</b> LiveData, Media3 transport, TimeEngine apply, EQ push.<br>
 * <b>IO:</b> upload, purge, HTTP probe, heavy file work.
 */
public final class DomainThreads {

    private static final String TAG = "DomainThreads";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Shared light IO for party media (upload/purge/probe helpers may use private pools). */
    private static final ExecutorService SHARED_IO = Executors.newFixedThreadPool(
            2,
            namedFactory("hb-io"));

    private DomainThreads() {}

    @NonNull
    public static Handler mainHandler() {
        return MAIN;
    }

    public static boolean isMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    /**
     * Run on main immediately if already there; otherwise post.
     */
    public static void runOnMain(@NonNull Runnable action) {
        if (isMainThread()) {
            action.run();
        } else {
            MAIN.post(action);
        }
    }

    /** Prefer for Media3 transport that must not sit behind a long queue. */
    public static void runOnMainAtFront(@NonNull Runnable action) {
        if (isMainThread()) {
            action.run();
        } else {
            MAIN.postAtFrontOfQueue(action);
        }
    }

    public static void postOnMain(@NonNull Runnable action) {
        MAIN.post(action);
    }

    public static void postOnMainDelayed(@NonNull Runnable action, long delayMs) {
        MAIN.postDelayed(action, Math.max(0L, delayMs));
    }

    public static void removeCallbacks(@NonNull Runnable action) {
        MAIN.removeCallbacks(action);
    }

    public static void removeAllMainCallbacks() {
        MAIN.removeCallbacksAndMessages(null);
    }

    /**
     * Diagnostic: log error if not main (does not crash release builds).
     */
    public static void assertMain(@NonNull String where) {
        if (!isMainThread()) {
            Log.e(TAG, "Expected main thread at " + where
                    + " (was " + Thread.currentThread().getName() + ")",
                    new IllegalStateException("not main: " + where));
        }
    }

    /**
     * Media3 transport boundary: always execute on main in FIFO order.
     * Normal play/pause/seek/queue commands must not jump the queue via
     * {@link #runOnMainAtFront}; reserve at-front for true latency emergencies only.
     */
    public static void runTransport(@NonNull Runnable action) {
        runOnMain(action);
    }

    /**
     * Shared IO pool — short party/media jobs. Prefer dedicated single-thread
     * executors for ordered upload streams.
     */
    @NonNull
    public static ExecutorService sharedIo() {
        return SHARED_IO;
    }

    @NonNull
    public static ExecutorService newSingleIo(@NonNull String name) {
        return Executors.newSingleThreadExecutor(namedFactory(name));
    }

    @NonNull
    private static ThreadFactory namedFactory(@NonNull String prefix) {
        AtomicInteger n = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }
}

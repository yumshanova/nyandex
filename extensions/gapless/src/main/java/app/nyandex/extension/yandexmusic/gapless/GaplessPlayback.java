/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.gapless;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Android runtime hooks injected by {@code GaplessPlaybackPatch} into Yandex Music's dual-player
 * manager ({@code CrossfadingExoPlayerImpl} / {@code InternalPlayerManager}).
 */
@SuppressWarnings("unused")
public final class GaplessPlayback {
    private static final String TAG = "NyandexGapless";
    private static final String PREFS_NAME = "nyandex";
    public static final String PREF_ENABLED = "gapless_playback";
    private static final long PENDING_ADVANCE_WINDOW_MS = 1500L;
    private static final long[] SNAPSHOT = new long[6];

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<Object, Object> MANAGER_TO_HOST = new WeakHashMap<>();

    private static volatile Context context;
    private static volatile boolean callIsCrossfading;
    private static volatile boolean callOutgoingPlayWhenReady;
    private static volatile long callOutgoingDurationMs = -1L;
    private static volatile long callOutgoingPosMs = -1L;
    private static volatile boolean callWasGaplessAdvance;

    private static volatile Object lastPreEofHost;
    private static volatile int lastPreEofPlayerHash;
    private static volatile long lastPreEofAtMs;

    private static Object activeMonitorHost;
    private static Object pendingStopHost;
    private static Object pendingStopPlayer;
    private static Runnable pendingStopRunnable;

    private static volatile Class<?> boundHostClass;
    private static volatile Method readSnapshotMethod;
    private static volatile Method triggerEndedMethod;
    private static volatile Method notifyReadyMethod;
    private static volatile Method stopPlayerMethod;
    private static volatile Method setPlayWhenReadyMethod;

    private static final Runnable POLL_RUNNABLE = GaplessPlayback::pollActiveHost;

    private GaplessPlayback() {
    }

    public static void install(Context appContext) {
        if (appContext == null) return;
        Context application = appContext.getApplicationContext();
        context = application != null ? application : appContext;
    }

    private static Context appContext() {
        Context current = context;
        if (current != null) return current;
        for (String helper : new String[]{"android.app.ActivityThread", "android.app.AppGlobals"}) {
            try {
                Class<?> cls = Class.forName(helper);
                String method = "android.app.ActivityThread".equals(helper)
                        ? "currentApplication"
                        : "getInitialApplication";
                Object app = cls.getMethod(method).invoke(null);
                if (app instanceof Context) {
                    install((Context) app);
                    return context;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static boolean isEnabled() {
        Context ctx = appContext();
        if (ctx == null) return true;
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs == null || prefs.getBoolean(PREF_ENABLED, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void ensureBindings(Object host) {
        if (host == null) return;
        Class<?> cls = host.getClass();
        if (cls == boundHostClass && readSnapshotMethod != null) return;
        try {
            Method read = cls.getMethod("nyandexReadSnapshot", Object.class, long[].class);
            Method ended = cls.getMethod("nyandexTriggerEnded", Object.class);
            Method ready = cls.getMethod("nyandexNotifyReady", Object.class);
            Method stop = cls.getMethod("nyandexStopPlayer", Object.class);
            Method pwr = cls.getMethod("nyandexSetPlayWhenReady", Object.class, boolean.class);
            read.setAccessible(true);
            ended.setAccessible(true);
            ready.setAccessible(true);
            stop.setAccessible(true);
            pwr.setAccessible(true);
            readSnapshotMethod = read;
            triggerEndedMethod = ended;
            notifyReadyMethod = ready;
            stopPlayerMethod = stop;
            setPlayWhenReadyMethod = pwr;
            boundHostClass = cls;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to bind gapless bridge methods on " + cls.getName(), t);
        }
    }

    /** Called at the start of {@code seekIfNeeded} to avoid flushing preheated buffers. */
    public static boolean shouldSkipSeek(int playbackState, long currentPosMs, Long targetStartPosMs) {
        return GaplessCore.shouldSkipSeek(isEnabled(), playbackState, currentPosMs, targetStartPosMs);
    }

    /**
     * Called at the entry of {@code swapPlayer(PrepareParams)} before swapping active and idle players.
     */
    public static void onEnterSwap(
            Object host,
            Object playerManager,
            boolean isCrossfading,
            boolean outgoingPlayWhenReady,
            long outgoingDurationMs,
            long outgoingPosMs) {
        ensureBindings(host);
        if (host != null && playerManager != null) {
            MANAGER_TO_HOST.put(playerManager, host);
        }
        MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
        activeMonitorHost = host;

        callIsCrossfading = isCrossfading;
        callOutgoingPlayWhenReady = outgoingPlayWhenReady;
        callOutgoingDurationMs = outgoingDurationMs;
        callOutgoingPosMs = outgoingPosMs;

        long now = SystemClock.elapsedRealtime();
        boolean matchesPending = host != null
                && host == lastPreEofHost
                && (now - lastPreEofAtMs) <= PENDING_ADVANCE_WINDOW_MS;
        callWasGaplessAdvance = matchesPending;
        if (matchesPending) {
            lastPreEofHost = null;
        }
    }

    /**
     * Coerces {@code seekIfNeeded}'s return value inside {@code swapPlayer} so non-crossfading
     * transitions skip the redundant {@code seekTo(pos - 1); seekTo(pos);} re-seek.
     */
    public static boolean coerceSkipReseek(boolean seekIfNeededResult) {
        if (seekIfNeededResult) return true;
        return GaplessCore.shouldSkipPreheatedReseek(isEnabled(), callIsCrossfading);
    }

    /**
     * Replaces {@code newKkv.setPlayWhenReady(false)} during a preheated swap: preserves playing
     * state immediately instead of pausing until asynchronous queue observers resume it, and syncs
     * listeners to {@code STATE_READY} when re-seek was skipped.
     */
    public static void applyPlayWhenReadyAndNotify(Object newKkv) {
        if (newKkv == null) return;
        Object host = activeMonitorHost;
        ensureBindings(host);
        boolean enabled = isEnabled();
        boolean crossfading = callIsCrossfading;
        boolean resume = GaplessCore.shouldResumeOnSwap(
                enabled,
                crossfading,
                callOutgoingPlayWhenReady,
                callWasGaplessAdvance);
        invokeSetPlayWhenReady(newKkv, resume);
        if (host != null && GaplessCore.shouldSkipPreheatedReseek(enabled, crossfading)) {
            invokeNotifyReady(host);
        }
    }

    /**
     * Stops the outgoing player either immediately or after its short remaining hardware tail drains.
     */
    public static void stopOutgoingPlayer(Object outgoingKkv) {
        if (outgoingKkv == null) return;
        Object host = activeMonitorHost;
        ensureBindings(host);
        flushPendingStopExcept(outgoingKkv);
        long delayMs = GaplessCore.computeTailStopDelayMs(
                isEnabled(),
                callIsCrossfading,
                callWasGaplessAdvance,
                callOutgoingDurationMs,
                callOutgoingPosMs);
        if (delayMs <= 0L) {
            invokeStopPlayer(outgoingKkv);
            return;
        }
        pendingStopHost = host;
        pendingStopPlayer = outgoingKkv;
        pendingStopRunnable = () -> {
            if (pendingStopPlayer == outgoingKkv) {
                pendingStopPlayer = null;
                pendingStopHost = null;
                pendingStopRunnable = null;
                invokeStopPlayer(outgoingKkv);
            }
        };
        MAIN_HANDLER.postDelayed(pendingStopRunnable, delayMs);
    }

    /** Called before {@code preHeatPlayer} stops or prepares an idle player wrapper. */
    public static void cancelScheduledStop(Object playerWrapper) {
        if (playerWrapper == null) return;
        if (playerWrapper == pendingStopPlayer) {
            if (pendingStopRunnable != null) {
                MAIN_HANDLER.removeCallbacks(pendingStopRunnable);
            }
            pendingStopPlayer = null;
            pendingStopHost = null;
            pendingStopRunnable = null;
        }
    }

    /** Called at the end of {@code swapPlayer(PrepareParams)}. */
    public static void onExitSwap(Object host) {
        callIsCrossfading = false;
        callWasGaplessAdvance = false;
        callOutgoingDurationMs = -1L;
        callOutgoingPosMs = -1L;
        scheduleMonitorOnMain(host);
    }

    /** Called right after {@code preHeatPlayer} finishes preparing {@code fyw.d}. */
    public static void onPreheated(Object playerManager) {
        if (playerManager == null) return;
        Object host = MANAGER_TO_HOST.get(playerManager);
        if (host != null) {
            scheduleMonitorOnMain(host);
        }
    }

    /** Called from {@code CrossfadingExoPlayerImpl.setPlayWhenReady(boolean)}. */
    public static void onPlayWhenReadyChanged(Object host, boolean playWhenReady) {
        if (host == null) return;
        ensureBindings(host);
        if (!playWhenReady) {
            MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
            flushPendingStop();
            return;
        }
        scheduleMonitorOnMain(host);
    }

    private static void scheduleMonitorOnMain(Object host) {
        if (host == null || !isEnabled()) return;
        Runnable start = () -> {
            activeMonitorHost = host;
            MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
            pollActiveHost();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            start.run();
        } else {
            MAIN_HANDLER.post(start);
        }
    }

    private static void pollActiveHost() {
        Object host = activeMonitorHost;
        if (host == null || !isEnabled()) return;
        if (!readSnapshot(host)) return;

        int state = (int) SNAPSHOT[0];
        boolean isPlaying = SNAPSHOT[1] != 0L;
        long posMs = SNAPSHOT[2];
        long durMs = SNAPSHOT[3];
        boolean hasPreheatedReady = SNAPSHOT[4] != 0L;
        int playerHash = (int) SNAPSHOT[5];

        if (!isPlaying || state != GaplessCore.STATE_READY || !hasPreheatedReady) {
            return;
        }

        if (GaplessCore.shouldTriggerPreEof(
                true,
                false,
                state,
                true,
                true,
                GaplessCore.STATE_READY,
                durMs,
                posMs)) {
            long now = SystemClock.elapsedRealtime();
            boolean duplicate = host == lastPreEofHost
                    && playerHash == lastPreEofPlayerHash
                    && (now - lastPreEofAtMs) < PENDING_ADVANCE_WINDOW_MS;
            if (!duplicate) {
                lastPreEofHost = host;
                lastPreEofPlayerHash = playerHash;
                lastPreEofAtMs = now;
                invokeTriggerEnded(host);
            }
            return;
        }

        long delayMs = GaplessCore.nextPollDelayMs(durMs, posMs);
        MAIN_HANDLER.postDelayed(POLL_RUNNABLE, delayMs);
    }

    private static void flushPendingStop() {
        flushPendingStopExcept(null);
    }

    private static void flushPendingStopExcept(Object keepPlayer) {
        Object player = pendingStopPlayer;
        if (player == null || player == keepPlayer) return;
        if (pendingStopRunnable != null) {
            MAIN_HANDLER.removeCallbacks(pendingStopRunnable);
        }
        pendingStopPlayer = null;
        pendingStopHost = null;
        pendingStopRunnable = null;
        invokeStopPlayer(player);
    }

    private static boolean readSnapshot(Object host) {
        Method method = readSnapshotMethod;
        if (method == null) return false;
        try {
            Object ok = method.invoke(null, host, SNAPSHOT);
            return Boolean.TRUE.equals(ok);
        } catch (Throwable t) {
            Log.e(TAG, "nyandexReadSnapshot failed", t);
            return false;
        }
    }

    private static void invokeTriggerEnded(Object host) {
        Method method = triggerEndedMethod;
        if (method == null || host == null) return;
        try {
            method.invoke(null, host);
        } catch (Throwable t) {
            Log.e(TAG, "nyandexTriggerEnded failed", t);
        }
    }

    private static void invokeNotifyReady(Object host) {
        Method method = notifyReadyMethod;
        if (method == null || host == null) return;
        try {
            method.invoke(null, host);
        } catch (Throwable t) {
            Log.e(TAG, "nyandexNotifyReady failed", t);
        }
    }

    private static void invokeStopPlayer(Object player) {
        Method method = stopPlayerMethod;
        if (method == null || player == null) return;
        try {
            method.invoke(null, player);
        } catch (Throwable t) {
            Log.e(TAG, "nyandexStopPlayer failed", t);
        }
    }

    private static void invokeSetPlayWhenReady(Object player, boolean playWhenReady) {
        Method method = setPlayWhenReadyMethod;
        if (method == null || player == null) return;
        try {
            method.invoke(null, player, playWhenReady);
        } catch (Throwable t) {
            Log.e(TAG, "nyandexSetPlayWhenReady failed", t);
        }
    }
}

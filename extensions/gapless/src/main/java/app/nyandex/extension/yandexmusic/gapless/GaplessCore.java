/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.gapless;

/**
 * Pure Java decision and timing logic for gapless playback transitions.
 * Kept free of Android framework dependencies so unit tests can exercise it directly on the JVM.
 */
public final class GaplessCore {
    public static final int STATE_READY = 3;
    public static final long SEEK_TOLERANCE_MS = 25L;
    public static final long PRE_EOF_LEAD_MS = 90L;
    public static final long TAIL_GRACE_MS = 45L;
    public static final long MAX_TAIL_HOLD_MS = 180L;
    public static final long FINE_POLL_WINDOW_MS = 400L;
    public static final long FINE_POLL_INTERVAL_MS = 12L;
    public static final long MIN_POLL_INTERVAL_MS = 120L;
    public static final long MIN_TRACK_DURATION_MS = 1500L;

    private GaplessCore() {
    }

    /**
     * Stock {@code InternalPlayerManager.seekIfNeeded} mistakenly calls {@code seekTo(0)} even
     * when both {@code currentPosMs} and {@code targetStartPosMs} are 0, flushing the preheated
     * ExoPlayer's decoded buffer. Skip seeking whenever the player is already {@code STATE_READY}
     * within {@link #SEEK_TOLERANCE_MS} of the target position.
     */
    public static boolean shouldSkipSeek(
            boolean enabled,
            int playbackState,
            long currentPosMs,
            Long targetStartPosMs) {
        if (!enabled || playbackState != STATE_READY) return false;
        long target = targetStartPosMs == null ? 0L : Math.max(targetStartPosMs, 0L);
        long current = Math.max(currentPosMs, 0L);
        return Math.abs(current - target) <= SEEK_TOLERANCE_MS;
    }

    /**
     * Stock {@code swapPlayer} executes a second {@code seekTo(pos - 1); seekTo(pos);} block
     * whenever {@code seekIfNeeded} returns {@code false}. Suppress that destructive re-seek for
     * non-crossfading transitions when gapless playback is enabled.
     */
    public static boolean shouldSkipPreheatedReseek(boolean enabled, boolean isCrossfading) {
        return enabled && !isCrossfading;
    }

    /**
     * During a preheated non-crossfading transition, avoid forcing {@code playWhenReady = false}
     * when the outgoing player was already playing or an automatic gapless transition triggered.
     */
    public static boolean shouldResumeOnSwap(
            boolean enabled,
            boolean isCrossfading,
            boolean outgoingPlayWhenReady,
            boolean pendingGaplessAdvance) {
        return enabled && !isCrossfading && (outgoingPlayWhenReady || pendingGaplessAdvance);
    }

    /**
     * Computes how long to let the outgoing player finish draining its remaining tail in the audio
     * mixer before calling {@code stop()}. Returns {@code 0} when stopping synchronously is appropriate
     * (crossfade active, gapless off, or swap happened outside a pre-EOF gapless transition).
     */
    public static long computeTailStopDelayMs(
            boolean enabled,
            boolean isCrossfading,
            boolean hadPendingGaplessAdvance,
            long outgoingDurationMs,
            long outgoingPosMs) {
        if (!enabled || isCrossfading || !hadPendingGaplessAdvance) return 0L;
        if (outgoingDurationMs <= 0L || outgoingPosMs < 0L) return TAIL_GRACE_MS;
        long remaining = outgoingDurationMs - outgoingPosMs;
        if (remaining <= 0L) return 0L;
        return Math.min(remaining + TAIL_GRACE_MS, MAX_TAIL_HOLD_MS);
    }

    /**
     * Whether to fire synthetic end-of-track completion slightly before {@code STATE_ENDED} so the
     * preheated next player spins up its {@code AudioTrack} just in time for zero dead air.
     */
    public static boolean shouldTriggerPreEof(
            boolean enabled,
            boolean isCrossfading,
            int activeState,
            boolean isPlaying,
            boolean hasPreheatedNext,
            int nextState,
            long durationMs,
            long currentPosMs) {
        if (!enabled || isCrossfading) return false;
        if (activeState != STATE_READY || !isPlaying) return false;
        if (!hasPreheatedNext || nextState != STATE_READY) return false;
        if (durationMs < MIN_TRACK_DURATION_MS || currentPosMs < 0L) return false;
        long remaining = durationMs - currentPosMs;
        return remaining > 0L && remaining <= PRE_EOF_LEAD_MS;
    }

    /**
     * Adaptive polling delay before checking active playback progress again: coarse while well
     * ahead of EOF, tight {@link #FINE_POLL_INTERVAL_MS} inside {@link #FINE_POLL_WINDOW_MS}.
     */
    public static long nextPollDelayMs(long durationMs, long currentPosMs) {
        if (durationMs < MIN_TRACK_DURATION_MS || currentPosMs < 0L) {
            return MIN_POLL_INTERVAL_MS;
        }
        long remaining = durationMs - currentPosMs;
        if (remaining <= FINE_POLL_WINDOW_MS) {
            return FINE_POLL_INTERVAL_MS;
        }
        return Math.max(MIN_POLL_INTERVAL_MS, remaining - FINE_POLL_WINDOW_MS);
    }
}

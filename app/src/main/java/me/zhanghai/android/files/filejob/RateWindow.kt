/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

/**
 * Transfer rate window, modeled after MoDuFTP's RateWindow.
 *
 * Speed is computed from how many bytes actually progressed within the recent [windowMs], blended
 * with the average speed since the first byte. SFTP/FTP writes only mean "buffered into the
 * channel" when the progress callback fires, so a single instantaneous delta would bounce between
 * bursts and stalls; the blended value is what should be shown in the UI.
 *
 * Time is always fed in by the caller (use SystemClock.elapsedRealtime()): NTP corrections and
 * sleep wake-ups can make wall clock jump.
 */
internal class RateWindow(private val windowMs: Long = 3_000) {

    private val at = ArrayDeque<Long>()
    private val bytes = ArrayDeque<Long>()
    private var firstAt = 0L
    private var firstBytes = 0L

    /** Time when the first sample arrived; 0 when no sample has been received yet. */
    val startedAt: Long
        get() = firstAt

    /**
     * MoDuFiles: forgets the samples taken before a pause, so that the paused time does not drag
     * the measured speed (and therefore the ETA) down after the transfer resumes.
     */
    fun pause() {
        at.clear()
        bytes.clear()
    }

    /** [cumulativeBytes] must be the cumulative byte count counted from the start of the transfer. */
    fun push(nowMs: Long, cumulativeBytes: Long) {
        if (firstAt == 0L) {
            firstAt = nowMs
            firstBytes = cumulativeBytes
        } else if (nowMs - at.last() < MIN_GAP_MS) {
            // The callbacks can be dense; sampling them all within the min gap doesn't help
            // the rate calculation at all.
            return
        }
        at.addLast(nowMs)
        bytes.addLast(cumulativeBytes)
        while (at.size > 2 && nowMs - at.first() > windowMs) {
            at.removeFirst()
            bytes.removeFirst()
        }
    }

    /**
     * Blended speed (bytes/second). Returns 0 while the window is still warming up — the first
     * few hundred milliseconds contain handshakes and TCP slow start, and an ETA computed from
     * that would only be misleading.
     */
    fun blendedSpeed(nowMs: Long, atEnd: Boolean = false): Long {
        if (at.isEmpty() || (!atEnd && nowMs - firstAt < WARMUP_MS)) {
            return 0
        }
        val recent = nowMs - at.first()
        val recentSpeed = if (recent > 0) {
            (bytes.last() - bytes.first()) * 1000 / recent
        } else {
            0
        }
        val overall = nowMs - firstAt
        val overallSpeed = if (overall > 0) {
            (bytes.last() - firstBytes) * 1000 / overall
        } else {
            0
        }
        return (RECENT_WEIGHT * recentSpeed + OVERALL_WEIGHT * overallSpeed)
            .toLong() / (RECENT_WEIGHT + OVERALL_WEIGHT)
    }

    companion object {

        private const val MIN_GAP_MS = 50L
        private const val WARMUP_MS = 500L
        private const val RECENT_WEIGHT = 3
        private const val OVERALL_WEIGHT = 1
    }
}
